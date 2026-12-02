/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 *
 *  Copyright (c) William278 <will27528@gmail.com>
 *  Copyright (c) contributors
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package net.william278.huskhomes.util;

import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.user.OnlineUser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import space.arim.morepaperlib.scheduling.AsynchronousScheduler;
import space.arim.morepaperlib.scheduling.AttachedScheduler;
import space.arim.morepaperlib.scheduling.RegionalScheduler;
import space.arim.morepaperlib.scheduling.ScheduledTask;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

public interface BukkitTask extends Task {

    class Sync extends Task.Sync implements BukkitTask {

        private volatile ScheduledTask task;
        private final @Nullable OnlineUser user;

        protected Sync(@NotNull HuskHomes plugin, @NotNull Runnable runnable,
                       @Nullable OnlineUser user, long delayTicks) {
            super(plugin, runnable, delayTicks);
            this.user = user;
        }

        @Override
        public void cancel() {
            super.cancel();
            if (task != null) {
                task.cancel();
            }
            ((BukkitHuskHomes) getPlugin()).getTasks().remove(this);
        }

        @Override
        public void run() {
            if (((BukkitHuskHomes) getPlugin()).isStopping()) {
                cancel();
                return;
            }
            if (isPluginDisabled()) {
                runnable.run();
                return;
            }
            if (cancelled) {
                return;
            }
            final Runnable action = trackedRunnable(this, runnable, false);

            // Use entity-specific scheduler if user is not null
            if (user != null) {
                final AttachedScheduler scheduler = ((BukkitHuskHomes) getPlugin()).getUserSyncScheduler(user);
                if (delayTicks > 0) {
                    this.task = scheduler.runDelayed(action, this::cancel, Math.max(1L, delayTicks));
                } else {
                    this.task = scheduler.run(action, this::cancel);
                }
                if (cancelled || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                    cancel();
                }
                return;
            }

            // Or default to the global scheduler
            final RegionalScheduler scheduler = ((BukkitHuskHomes) getPlugin()).getSyncScheduler();
            if (delayTicks > 0) {
                this.task = scheduler.runDelayed(action, delayTicks);
            } else {
                this.task = scheduler.run(action);
            }
            if (cancelled || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                cancel();
            }
        }
    }

    class Async extends Task.Async implements BukkitTask {

        private volatile ScheduledTask task;

        protected Async(@NotNull HuskHomes plugin, @NotNull Runnable runnable, long delayTicks) {
            super(plugin, runnable, delayTicks);
        }

        @Override
        public void cancel() {
            super.cancel();
            if (task != null) {
                task.cancel();
            }
            ((BukkitHuskHomes) getPlugin()).getTasks().remove(this);
        }

        @Override
        public void run() {
            if (((BukkitHuskHomes) getPlugin()).isStopping()) {
                cancel();
                return;
            }
            if (isPluginDisabled()) {
                runnable.run();
                return;
            }
            if (cancelled) {
                return;
            }
            final Runnable action = trackedRunnable(this, runnable, false);

            final AsynchronousScheduler scheduler = ((BukkitHuskHomes) getPlugin()).getAsyncScheduler();
            if (delayTicks > 0) {
                this.task = scheduler.runDelayed(
                        action,
                        Duration.of(delayTicks * 50L, ChronoUnit.MILLIS)
                );
            } else {
                this.task = scheduler.run(action);
            }
            if (cancelled || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                cancel();
            }
        }
    }

    class Repeating extends Task.Repeating implements BukkitTask {

        private volatile ScheduledTask task;
        private final @Nullable OnlineUser user;

        protected Repeating(@NotNull HuskHomes plugin, @NotNull Runnable runnable,
                            @Nullable OnlineUser user, long repeatingTicks) {
            super(plugin, runnable, repeatingTicks);
            this.user = user;
        }

        @Override
        public void cancel() {
            super.cancel();
            if (task != null) {
                task.cancel();
            }
            ((BukkitHuskHomes) getPlugin()).getTasks().remove(this);
        }

        @Override
        public void run() {
            if (isPluginDisabled() || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                return;
            }

            if (!cancelled) {
                final Runnable action = trackedRunnable(this, runnable, true);
                if (user != null) {
                    final AttachedScheduler scheduler = ((BukkitHuskHomes) getPlugin()).getUserSyncScheduler(user);
                    this.task = scheduler.runAtFixedRate(action, this::cancel, 1L, Math.max(1L, repeatingTicks));
                    if (cancelled || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                        cancel();
                    }
                    return;
                }
                final AsynchronousScheduler scheduler = ((BukkitHuskHomes) getPlugin()).getAsyncScheduler();
                this.task = scheduler.runAtFixedRate(
                        action, Duration.ZERO,
                        Duration.of(Math.max(1L, repeatingTicks) * 50L, ChronoUnit.MILLIS)
                );
                if (cancelled || ((BukkitHuskHomes) getPlugin()).isStopping()) {
                    cancel();
                }
            }
        }
    }

    // Returns if the Bukkit HuskHomes plugin is disabled
    default boolean isPluginDisabled() {
        return !((BukkitHuskHomes) getPlugin()).isEnabled();
    }

    default Runnable trackedRunnable(@NotNull Task.Base task, @NotNull Runnable runnable, boolean repeating) {
        final BukkitHuskHomes plugin = (BukkitHuskHomes) getPlugin();
        plugin.getTasks().add(task);
        if (plugin.isStopping()) {
            task.cancel();
        }
        return () -> {
            try {
                if (!plugin.isStopping() && plugin.getTasks().contains(task)) {
                    runnable.run();
                }
            } catch (RuntimeException | Error error) {
                task.cancel();
                throw error;
            } finally {
                if (!repeating || plugin.isStopping()) {
                    plugin.getTasks().remove(task);
                }
            }
        };
    }

    interface Supplier extends Task.Supplier {

        @NotNull
        @Override
        default Task.Sync getSyncTask(@NotNull Runnable runnable, @Nullable OnlineUser user, long delayTicks) {
            return new Sync(getPlugin(), runnable, user, delayTicks);
        }

        @NotNull
        @Override
        default Task.Async getAsyncTask(@NotNull Runnable runnable, long delayTicks) {
            return new Async(getPlugin(), runnable, delayTicks);
        }

        @NotNull
        @Override
        default Task.Repeating getRepeatingTask(@NotNull Runnable runnable,
                                                @Nullable OnlineUser user, long repeatingTicks) {
            return new Repeating(getPlugin(), runnable, user, repeatingTicks);
        }

        @Override
        default void cancelTasks() {
            final BukkitHuskHomes plugin = (BukkitHuskHomes) getPlugin();
            plugin.getTasks().forEach(Task.Base::cancel);
            plugin.getTasks().clear();
            if (plugin.getMorePaperLib() != null) {
                plugin.getScheduler().cancelGlobalTasks();
            }
        }

    }

}
