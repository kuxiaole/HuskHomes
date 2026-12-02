/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.random;

import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.config.Settings;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.util.Task;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/** Server-local candidates shared by commands, Redis requests, and inbound RTP continuations. */
public final class QueuedRandomTeleportEngine extends RandomTeleportEngine {

    private final RandomTeleportEngine generator;
    private final boolean enabled;
    private final int capacity;
    private final int concurrency;
    private final long interval;
    private final long maxAgeNanos;
    // All mutable queue state is protected by this engine's monitor; no IO is awaited under it.
    private final Map<UUID, WorldQueue> queues = new LinkedHashMap<>();
    private final Set<CompletableFuture<?>> requests = new HashSet<>();
    private Task.Repeating refillTask;
    private Task.Sync refreshTask;
    private boolean refreshPending;
    private boolean closed;
    private int generating;
    private int nextWorld;

    public QueuedRandomTeleportEngine(@NotNull HuskHomes plugin, @NotNull RandomTeleportEngine generator) {
        super(plugin, generator.getName() + " (Queued)");
        this.generator = generator;
        maxAttempts = generator.maxAttempts;
        final Settings.RtpSettings.QueueSettings settings = plugin.getSettings().getRtp().getQueue();
        enabled = settings.isEnabled();
        capacity = Math.max(1, Math.min(256, settings.getSize()));
        concurrency = Math.max(1, Math.min(8, settings.getMaxConcurrentGenerations()));
        interval = Math.max(1, Math.min(1200, settings.getRefillIntervalTicks()));
        maxAgeNanos = TimeUnit.SECONDS.toNanos(Math.max(1, Math.min(86400, settings.getMaxAgeSeconds())));
    }

    @Override
    public synchronized void start() {
        if (!closed && enabled && refillTask == null) {
            refillTask = plugin.getRepeatingTask(this::scheduleRefill, interval);
            refillTask.run();
        }
    }

    private synchronized void scheduleRefill() {
        if (closed || refreshPending) {
            return;
        }
        refreshPending = true;
        // Enumerate loaded worlds on the global scheduler. Chunk work uses the platform's region path.
        try {
            refreshTask = plugin.getSyncTask(() -> {
                try {
                    refill(plugin.getWorlds());
                } finally {
                    synchronized (this) {
                        refreshPending = false;
                        refreshTask = null;
                    }
                }
            }, null, 1L);
            refreshTask.run();
        } catch (RuntimeException error) {
            refreshPending = false;
            if (refreshTask != null) {
                refreshTask.cancel();
                refreshTask = null;
            }
            plugin.log(Level.WARNING, "Failed to schedule RTP candidate refill", error);
        }
    }

    private void refill(List<World> worlds) {
        final List<WorldQueue> selected = new ArrayList<>();
        synchronized (this) {
            if (closed) {
                return;
            }
            final Set<UUID> loaded = new HashSet<>();
            for (World world : worlds) {
                if (plugin.getSettings().getRtp().isWorldRtpRestricted(world)) {
                    continue;
                }
                loaded.add(world.getUuid());
                final Location center = getCenterPoint(world);
                final WorldQueue previous = queues.get(world.getUuid());
                if (previous == null || !previous.matches(center)) {
                    queues.put(world.getUuid(), new WorldQueue(world, center));
                }
            }
            queues.keySet().retainAll(loaded);
            final List<WorldQueue> available = new ArrayList<>(queues.values());
            for (int i = 0; i < available.size() && generating < concurrency; i++) {
                final WorldQueue queue = available.get(Math.floorMod(nextWorld++, available.size()));
                discardExpired(queue);
                if (!queue.generating && queue.candidates.size() < capacity) {
                    queue.generating = true;
                    generating++;
                    selected.add(queue);
                }
            }
        }
        for (WorldQueue queue : selected) {
            track(() -> generate(queue.world, new String[0]))
                    .whenComplete((position, error) -> {
                        synchronized (this) {
                            generating--;
                            queue.generating = false;
                            if (closed || queues.get(queue.world.getUuid()) != queue) {
                                return;
                            }
                            if (error != null) {
                                if (!queue.warned) {
                                    plugin.log(Level.WARNING, "Failed to refill RTP candidates for "
                                            + queue.world.getName(), error);
                                    queue.warned = true;
                                }
                                return;
                            }
                            position.filter(p -> p.getWorld().equals(queue.world))
                                    .filter(p -> p.getServer().equals(plugin.getServerName()))
                                    .ifPresent(p -> {
                                        queue.warned = false;
                                        final Candidate candidate = new Candidate(p.getX(), p.getY(), p.getZ(), System.nanoTime());
                                        if (queue.candidates.size() < capacity && queue.candidates.stream().noneMatch(
                                                existing -> existing.x == candidate.x && existing.z == candidate.z)) {
                                            queue.candidates.addLast(candidate);
                                        }
                                    });
                        }
                    });
        }
    }

    @Override
    public CompletableFuture<Optional<Position>> getRandomPosition(@NotNull World world, @NotNull String[] args) {
        return this.<Position>track(() -> {
            if (plugin.getSettings().getRtp().isWorldRtpRestricted(world)) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            final Candidate candidate = enabled && args.length == 0 ? poll(world) : null;
            if (candidate == null) {
                return generate(world, args);
            }
            // Reserve by removing before any asynchronous work; never hand the same entry to two requests.
            return track(() -> plugin.findSafeRtpLocation(Location.at(candidate.x, candidate.y, candidate.z, world))
                    .orTimeout(30, TimeUnit.SECONDS))
                    .handle((location, error) -> error == null ? location : Optional.<Location>empty())
                    .thenCompose(location -> location.isPresent()
                            ? CompletableFuture.completedFuture(location.map(p -> Position.at(p, plugin.getServerName())))
                            : track(() -> generate(world, args)));
        }).handle((position, error) -> {
            synchronized (this) {
                if (closed) {
                    return Optional.empty();
                }
                if (error != null) {
                    plugin.log(Level.WARNING, "Failed to find an RTP location in " + world.getName(), error);
                    return Optional.empty();
                }
                return position;
            }
        });
    }

    private CompletableFuture<Optional<Position>> generate(World world, String[] args) {
        generator.maxAttempts = maxAttempts;
        return generator.getRandomPosition(world, args).orTimeout(30, TimeUnit.SECONDS);
    }

    private synchronized Candidate poll(World world) {
        final WorldQueue queue = queues.get(world.getUuid());
        if (queue == null) {
            return null;
        }
        if (!queue.matches(getCenterPoint(world))) {
            queues.remove(world.getUuid());
            return null;
        }
        discardExpired(queue);
        return queue.candidates.pollFirst();
    }

    private void discardExpired(WorldQueue queue) {
        final long now = System.nanoTime();
        while (!queue.candidates.isEmpty() && now - queue.candidates.peekFirst().created >= maxAgeNanos) {
            queue.candidates.removeFirst();
        }
    }

    private synchronized <T> CompletableFuture<Optional<T>> track(Supplier<CompletableFuture<Optional<T>>> action) {
        if (closed) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        final CompletableFuture<Optional<T>> future;
        try {
            future = action.get();
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
        requests.add(future);
        future.whenComplete((result, error) -> {
            synchronized (this) {
                requests.remove(future);
            }
        });
        return future;
    }

    @Override
    public void close() {
        final List<CompletableFuture<?>> pending;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            if (refillTask != null) {
                refillTask.cancel();
            }
            if (refreshTask != null) {
                refreshTask.cancel();
            }
            queues.clear();
            pending = new ArrayList<>(requests);
            requests.clear();
        }
        pending.forEach(future -> future.cancel(false));
        generator.close();
    }

    private record Candidate(double x, double y, double z, long created) {
    }

    private static final class WorldQueue {
        private final World world;
        private final long centerX;
        private final long centerZ;
        private final Deque<Candidate> candidates = new ArrayDeque<>();
        private boolean generating;
        private boolean warned;

        private WorldQueue(World world, Location center) {
            this.world = World.from(world.getName(), world.getUuid(), world.getEnvironment());
            centerX = Math.round(center.getX());
            centerZ = Math.round(center.getZ());
        }

        private boolean matches(Location center) {
            return centerX == Math.round(center.getX()) && centerZ == Math.round(center.getZ());
        }
    }
}
