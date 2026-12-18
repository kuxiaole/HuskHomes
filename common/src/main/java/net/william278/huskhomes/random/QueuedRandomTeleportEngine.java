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
import java.util.logging.Level;

/** Server-local candidates shared by commands, Redis requests, and inbound RTP continuations. */
public final class QueuedRandomTeleportEngine extends RandomTeleportEngine {

    private final RandomTeleportEngine generator;
    private final boolean enabled;
    private final int capacity;
    private final int concurrency;
    private final long interval;
    private final long maxAgeNanos;
    private final long timeoutMillis;
    // Only UUIDs survive a built-in engine reload. Synchronize reservations across both engines.
    private final Set<UUID> inFlight;
    // All other mutable queue state is protected by this engine's monitor.
    private final Map<UUID, WorldQueue> queues = new LinkedHashMap<>();
    private final Set<RtpSearch> requests = new HashSet<>();
    private Task.Repeating refillTask;
    private Task.Sync refreshTask;
    private volatile boolean closed;
    private int nextWorld;

    public QueuedRandomTeleportEngine(@NotNull HuskHomes plugin, @NotNull RandomTeleportEngine generator) {
        this(plugin, generator, TimeUnit.SECONDS.toMillis(30));
    }

    QueuedRandomTeleportEngine(HuskHomes plugin, RandomTeleportEngine generator, long timeoutMillis) {
        super(plugin, generator.getName() + " (Queued)");
        this.generator = generator;
        this.timeoutMillis = timeoutMillis;
        inFlight = plugin.getRandomTeleportEngine() instanceof QueuedRandomTeleportEngine previous
                ? previous.inFlight : new HashSet<>();
        maxAttempts = generator.maxAttempts;
        final Settings.RtpSettings.QueueSettings settings = plugin.getSettings().getRtp().getQueue();
        enabled = settings.isEnabled();
        capacity = Math.max(1, Math.min(256, settings.getSize()));
        concurrency = Math.max(1, Math.min(8, settings.getMaxConcurrentGenerations()));
        interval = Math.max(1, Math.min(1200, settings.getRefillIntervalTicks()));
        maxAgeNanos = TimeUnit.SECONDS.toNanos(Math.max(1, Math.min(86400, settings.getMaxAgeSeconds())));
    }

    @Override
    public void start() {
        if (!enabled || closed) return;
        final Task.Repeating task = plugin.getRepeatingTask(this::scheduleRefill, interval);
        synchronized (this) {
            if (closed || refillTask != null) return;
            refillTask = task;
        }
        task.run();
    }

    private void scheduleRefill() {
        final Task.Sync task = plugin.getSyncTask(() -> {
            try {
                if (!closed) refill(plugin.getWorlds());
            } finally {
                synchronized (this) {
                    refreshTask = null;
                }
            }
        }, null, 1L);
        synchronized (this) {
            if (closed || refreshTask != null) return;
            refreshTask = task;
        }
        // A scheduler can hold its own lock while running a callback which enters this engine.
        try {
            task.run();
        } catch (RuntimeException error) {
            synchronized (this) {
                if (refreshTask == task) refreshTask = null;
            }
            task.cancel();
            plugin.log(Level.WARNING, "Failed to schedule RTP candidate refill", error);
        }
    }

    private void refill(List<World> worlds) {
        final List<WorldQueue> selected = new ArrayList<>();
        final List<RtpSearch> stale = new ArrayList<>();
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
                    if (previous != null && previous.search != null) stale.add(previous.search);
                    queues.put(world.getUuid(), new WorldQueue(world, center));
                }
            }
            queues.values().removeIf(queue -> {
                if (loaded.contains(queue.world.getUuid())) return false;
                if (queue.search != null) stale.add(queue.search);
                return true;
            });
            final List<WorldQueue> available = new ArrayList<>(queues.values());
            synchronized (inFlight) {
                for (int i = 0; i < available.size() && inFlight.size() < concurrency; i++) {
                    final WorldQueue queue = available.get(Math.floorMod(nextWorld++, available.size()));
                    discardExpired(queue);
                    if (queue.skipPasses > 0) {
                        queue.skipPasses--;
                    } else if (queue.candidates.size() < capacity && inFlight.add(queue.world.getUuid())) {
                        queue.search = new RtpSearch(plugin, queue.world, RtpSearch.Source.REFILL, false);
                        selected.add(queue);
                    }
                }
            }
        }
        stale.forEach(search -> search.response.cancel(false));
        for (WorldQueue queue : selected) {
            final RtpSearch search = queue.search;
            search.response.whenComplete((position, error) -> finishRefill(queue, search, position, error));
            // A timeout only completes the response. Release the reservation on the real work's completion.
            startSearch(search, queue.world, new String[0], null).whenComplete((ignored, error) -> {
                synchronized (this) {
                    queue.search = null;
                    synchronized (inFlight) {
                        inFlight.remove(queue.world.getUuid());
                    }
                }
            });
        }
    }

    private void finishRefill(WorldQueue queue, RtpSearch search, Optional<Position> position, Throwable error) {
        synchronized (this) {
            if (closed || queues.get(queue.world.getUuid()) != queue) return;
            if (error == null && position.isPresent() && position.get().getWorld().equals(queue.world)
                    && position.get().getServer().equals(plugin.getServerName())) {
                queue.failures = 0;
                queue.skipPasses = 0;
                final Position p = position.get();
                if (queue.candidates.size() < capacity && queue.candidates.stream().noneMatch(
                        existing -> existing.x == p.getX() && existing.z == p.getZ())) {
                    queue.candidates.addLast(new Candidate(p.getX(), p.getY(), p.getZ(), System.nanoTime()));
                }
                return;
            }
            queue.skipPasses = 1 << Math.min(queue.failures++, 5);
            if (error == null || (queue.failures > 1 && queue.failures % 10 != 0)) return;
        }
        plugin.log(Level.WARNING, "Failed to refill RTP candidates for " + queue.world.getName()
                + " " + search.details(), error);
    }

    @Override
    public CompletableFuture<Optional<Position>> getRandomPosition(@NotNull World world, @NotNull String[] args) {
        return request(world, args, RtpSearch.Source.LOCAL);
    }

    @Override
    public CompletableFuture<Optional<Position>> getCrossServerPosition(@NotNull World world) {
        return request(world, new String[0], RtpSearch.Source.CROSS_SERVER);
    }

    private CompletableFuture<Optional<Position>> request(World world, String[] args, RtpSearch.Source source) {
        if (plugin.getSettings().getRtp().isWorldRtpRestricted(world)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        final Candidate candidate = enabled && args.length == 0 ? poll(world) : null;
        if (candidate == null) return fresh(world, args, source);
        final RtpSearch search = new RtpSearch(plugin, world, source, true);
        startSearch(search, world, args, candidate);
        return search.response.handle((position, error) -> error == null ? position : Optional.<Position>empty())
                .thenCompose(position -> {
                    if (closed) return CompletableFuture.completedFuture(Optional.empty());
                    return position.isPresent() ? CompletableFuture.completedFuture(position) : fresh(world, args, source);
                });
    }

    private CompletableFuture<Optional<Position>> fresh(World world, String[] args, RtpSearch.Source source) {
        final RtpSearch search = new RtpSearch(plugin, world, source, false);
        startSearch(search, world, args, null);
        return search.response.handle((position, error) -> {
            if (closed) return Optional.empty();
            if (error == null) return position;
            plugin.log(Level.WARNING, "Failed to find an RTP location in " + world.getName()
                    + " " + search.details(), error);
            return Optional.empty();
        });
    }

    private CompletableFuture<Optional<Position>> startSearch(RtpSearch search, World world, String[] args,
                                                               Candidate candidate) {
        synchronized (this) {
            if (!closed) requests.add(search);
        }
        search.onFinish(() -> {
            synchronized (this) {
                requests.remove(search);
            }
        });
        if (closed || !search.active()) {
            search.response.cancel(false);
            return search.response;
        }
        search.response.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
        try {
            generator.maxAttempts = maxAttempts;
            final CompletableFuture<Optional<Position>> work = candidate == null
                    ? generator.generate(world, args, search)
                    : search.check(Location.at(candidate.x, candidate.y, candidate.z, world))
                    .thenApply(result -> result.map(p -> Position.at(p, plugin.getServerName())));
            return work.whenComplete((position, error) -> {
                final boolean accepted = error == null ? search.response.complete(position)
                        : search.response.completeExceptionally(error);
                if (!accepted) search.completed("work", error);
            });
        } catch (Exception e) {
            search.response.completeExceptionally(e);
            return search.response;
        }
    }

    private Candidate poll(World world) {
        final RtpSearch stale;
        synchronized (this) {
            final WorldQueue queue = queues.get(world.getUuid());
            if (queue == null) return null;
            if (queue.matches(getCenterPoint(world))) {
                discardExpired(queue);
                return queue.candidates.pollFirst();
            }
            queues.remove(world.getUuid());
            stale = queue.search;
        }
        if (stale != null) stale.response.cancel(false);
        return null;
    }

    private void discardExpired(WorldQueue queue) {
        final long now = System.nanoTime();
        while (!queue.candidates.isEmpty() && now - queue.candidates.peekFirst().created >= maxAgeNanos) {
            queue.candidates.removeFirst();
        }
    }

    @Override
    public void close() {
        final List<RtpSearch> pending;
        final Task.Repeating timer;
        final Task.Sync refresh;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            timer = refillTask;
            refresh = refreshTask;
            refillTask = null;
            refreshTask = null;
            queues.clear();
            pending = new ArrayList<>(requests);
            requests.clear();
        }
        if (timer != null) timer.cancel();
        if (refresh != null) refresh.cancel();
        pending.forEach(search -> search.response.cancel(false));
        generator.close();
    }

    private record Candidate(double x, double y, double z, long created) {
    }

    private static final class WorldQueue {
        private final World world;
        private final long centerX;
        private final long centerZ;
        private final Deque<Candidate> candidates = new ArrayDeque<>();
        private RtpSearch search;
        private int failures;
        private int skipPasses;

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
