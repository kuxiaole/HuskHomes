/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.random;

import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;

import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

/** A caller's deadline and diagnostic context, independent of the underlying chunk work. */
public final class RtpSearch {
    enum Source { REFILL, LOCAL, CROSS_SERVER }

    private static final AtomicLong IDS = new AtomicLong();
    private static long windowStart;
    private static int lines;
    private static int suppressed;

    final CompletableFuture<Optional<Position>> response = new CompletableFuture<>();
    private final HuskHomes plugin;
    private final long started = System.nanoTime();
    private final String description;
    private final boolean diagnostics;
    private final boolean refill;
    private volatile String target = "attempt=0";
    private volatile String stage = "scheduled";
    private int attempt;

    RtpSearch(HuskHomes plugin, World world, Source source, boolean recheck) {
        this.plugin = plugin;
        refill = source == Source.REFILL;
        diagnostics = plugin.getSettings().getRtp().isDiagnostics();
        description = "id=" + IDS.incrementAndGet() + " source=" + source
                + " mode=" + (recheck ? "recheck" : "generate") + " world=" + world.getName();
        response.whenComplete((position, error) -> {
            if (diagnostics) {
                log(error == null ? (position.isPresent() ? "success" : "empty") : outcome(error));
            }
        });
    }

    public boolean active() {
        return !response.isDone();
    }

    public boolean isRefill() {
        return refill;
    }

    void onFinish(Runnable cleanup) {
        response.whenComplete((position, error) -> cleanup.run());
    }

    /** Detach completed attempts so a slow retry cannot retain previous snapshots and scheduler handles. */
    public void cancelPending(CompletableFuture<?> stage, Runnable cancel) {
        final AtomicReference<Runnable> pending = new AtomicReference<>(cancel);
        stage.whenComplete((ignored, error) -> pending.set(null));
        onFinish(() -> {
            final Runnable action = pending.getAndSet(null);
            if (action != null) action.run();
        });
    }

    CompletableFuture<Optional<Location>> check(Location location) {
        if (!active()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        target = "attempt=" + ++attempt + " chunk=(" + ((int) Math.floor(location.getX()) >> 4)
                + "," + ((int) Math.floor(location.getZ()) >> 4) + ")";
        stage("check");
        return plugin.findSafeRtpLocation(location, this);
    }

    public void stage(String name) {
        stage = name;
        if (diagnostics) {
            log(active() ? "start" : "late");
        }
    }

    public void completed(String name, Throwable error) {
        if (diagnostics) {
            log((active() ? "" : "late-") + name + "-" + (error == null ? "success" : outcome(error)));
        }
    }

    String details() {
        return description + " " + target + " stage=" + stage
                + " elapsed_ms=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private static String outcome(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof TimeoutException) return "timeout";
        if (error instanceof CancellationException) return "cancelled";
        return "failed-" + error.getClass().getSimpleName();
    }

    private void log(String event) {
        final long now = System.nanoTime();
        final int skipped;
        synchronized (RtpSearch.class) {
            if (now - windowStart >= TimeUnit.SECONDS.toNanos(1)) {
                windowStart = now;
                lines = 0;
            }
            if (lines >= 40) {
                suppressed++;
                return;
            }
            lines++;
            skipped = suppressed;
            suppressed = 0;
        }
        plugin.log(Level.INFO, "[RTP] " + details() + " event=" + event + " time_ms=" + System.currentTimeMillis()
                + (skipped == 0 ? "" : " suppressed=" + skipped));
    }
}
