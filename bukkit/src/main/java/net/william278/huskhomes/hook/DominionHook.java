/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.hook;

import cn.lunadeer.dominion.api.DominionAPI;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.position.Location;
import org.jetbrains.annotations.NotNull;
import space.arim.morepaperlib.scheduling.ScheduledTask;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

@PluginHook(name = "Dominion", register = PluginHook.Register.ON_ENABLE)
public final class DominionHook extends Hook {
    private final BukkitHuskHomes bukkit;
    private final Set<CompletableFuture<Boolean>> checks = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean warned = new AtomicBoolean();
    private volatile boolean closed = true;

    public DominionHook(@NotNull BukkitHuskHomes plugin) {
        super(plugin);
        bukkit = plugin;
    }

    @Override
    public void load() {
        Objects.requireNonNull(DominionAPI.getInstance(), "Dominion API is not ready");
        closed = false;
        plugin.log(Level.INFO, "Dominion RTP avoidance enabled on this destination server");
    }

    public CompletableFuture<Boolean> isRtpAllowed(@NotNull Location location) {
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        checks.add(result);
        result.whenComplete((allowed, error) -> checks.remove(result));
        if (closed || bukkit.isStopping()) {
            result.complete(false);
            return result;
        }
        try {
            final org.bukkit.Location target = BukkitHuskHomes.Adapter.adapt(location);
            if (target == null || target.getWorld() == null) {
                result.complete(false);
                return result;
            }
            final ScheduledTask task = bukkit.getScheduler().regionSpecificScheduler(target).runDelayed(() -> {
                if (result.isDone()) {
                    return;
                }
                if (closed || bukkit.isStopping() || !bukkit.getServer().getPluginManager().isPluginEnabled("Dominion")) {
                    result.complete(false);
                    return;
                }
                try {
                    final DominionAPI api = Objects.requireNonNull(DominionAPI.getInstance(), "Dominion API is not ready");
                    // Check the resolved feet and head blocks, including parent and child claims.
                    final boolean allowed = api.getDominion(target) == null
                            && api.getDominion(target.clone().add(0, 1, 0)) == null;
                    result.complete(!closed && !bukkit.isStopping() && allowed);
                } catch (RuntimeException | LinkageError error) {
                    fail(result, error);
                }
            }, 1L);
            result.whenComplete((allowed, error) -> task.cancel());
            result.completeOnTimeout(false, 30, TimeUnit.SECONDS);
        } catch (RuntimeException | LinkageError error) {
            fail(result, error);
        }
        return result;
    }

    private void fail(CompletableFuture<Boolean> result, Throwable error) {
        if (warned.compareAndSet(false, true)) {
            plugin.log(Level.WARNING, "Dominion RTP check failed; rejecting destinations until checks recover", error);
        }
        result.complete(false);
    }

    @Override
    public void unload() {
        closed = true;
        checks.forEach(result -> result.complete(false));
        checks.clear();
    }
}
