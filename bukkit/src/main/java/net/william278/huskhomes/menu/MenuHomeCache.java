/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.user.User;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Placeholder callbacks read snapshots; they never wait for the database. */
final class MenuHomeCache implements AutoCloseable {
    private final BukkitHuskHomes plugin;
    private final MenuConfiguration config;
    private final Cache<UUID, List<MenuEntry>> cache;
    private final Map<UUID, CompletableFuture<List<MenuEntry>>> pending = new ConcurrentHashMap<>();
    private boolean closed;

    MenuHomeCache(BukkitHuskHomes plugin, MenuConfiguration config) {
        this.plugin = plugin;
        this.config = config;
        this.cache = CacheBuilder.newBuilder().maximumSize(4096).expireAfterWrite(
                MenuConfiguration.clamp(config.homes().getInt("placeholders.cache-seconds", 30), 1, 3600),
                TimeUnit.SECONDS).build();
    }

    synchronized void remember(UUID user, List<MenuEntry> homes) {
        if (!closed && plugin.getOnlineUserMap().containsKey(user)) cache.put(user, List.copyOf(homes));
    }

    synchronized void forget(UUID user) {
        cache.invalidate(user);
        final var previous = pending.remove(user);
        if (previous != null) previous.cancel(false);
    }

    synchronized String value(UUID id, String key) {
        if (closed) return "";
        final OnlineUser online = plugin.getOnlineUserMap().get(id);
        if (online == null) return "";
        final List<MenuEntry> cached = cache.getIfPresent(id);
        if (cached == null && !pending.containsKey(id)) {
            final User user = User.of(id, online.getName());
            final CompletableFuture<List<MenuEntry>> future = new CompletableFuture<>();
            pending.put(id, future);
            final var task = plugin.getAsyncTask(() -> {
                if (future.isDone()) return;
                try {
                    future.complete(plugin.getDatabase().getHomes(user).stream().map(MenuEntry::position)
                            .sorted(Comparator.comparing(MenuEntry::name, String.CASE_INSENSITIVE_ORDER)).toList());
                } catch (Throwable error) {
                    future.completeExceptionally(error);
                }
            }, 0);
            future.whenComplete((value, error) -> task.cancel());
            future.orTimeout(5, TimeUnit.SECONDS).whenComplete((homes, error) -> {
                synchronized (this) {
                    if (!pending.remove(id, future) || closed) return;
                    if (error == null && plugin.getOnlineUserMap().get(id) == online) remember(id, homes);
                }
            });
            task.run();
        }
        return format(cached, key, config);
    }

    static String format(List<MenuEntry> cached, String key, MenuConfiguration config) {
        final List<MenuEntry> homes = cached == null ? List.of() : cached;
        final String none = config.homes().getString("placeholders.none", "无");
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "status" -> config.homes().getString(cached == null ? "placeholders.loading" : "placeholders.ready", "");
            case "homes", "home_count" -> Integer.toString(homes.size());
            case "public_homes" -> Long.toString(homes.stream().filter(MenuEntry::publicHome).count());
            case "private_homes" -> Long.toString(homes.stream().filter(h -> !h.publicHome()).count());
            case "home_names" -> homes.isEmpty() ? none : String.join(", ", homes.stream().map(MenuEntry::name).toList());
            case "first_home" -> homes.isEmpty() ? none : homes.get(0).name();
            case "last_home" -> homes.isEmpty() ? none : homes.get(homes.size() - 1).name();
            default -> null;
        };
    }

    @Override
    public synchronized void close() {
        closed = true;
        final var futures = List.copyOf(pending.values());
        pending.clear();
        futures.forEach(f -> f.cancel(false));
        cache.invalidateAll();
    }
}
