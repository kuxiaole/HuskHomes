/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.skinsrestorer.api.SkinsRestorerProvider;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Optional API isolated so a server without SkinsRestorer can load the menus. */
final class MenuSkins implements AutoCloseable {
    private final ExecutorService executor;
    private final Cache<UUID, Optional<Texture>> cache;
    private final Map<UUID, CompletableFuture<Optional<Texture>>> pending = new ConcurrentHashMap<>();
    private final boolean onlineMode;
    private volatile boolean closed;

    MenuSkins(MenuConfiguration config, boolean onlineMode) {
        this.onlineMode = onlineMode;
        final int threads = MenuConfiguration.clamp(config.teleports().getInt("menu.skin-threads", 2), 1, 8);
        executor = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(128), r -> {
            final Thread thread = new Thread(r, "HuskHomes-menu-skins");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
        cache = CacheBuilder.newBuilder().maximumSize(4096).expireAfterWrite(
                MenuConfiguration.clamp(config.teleports().getInt("menu.skin-cache-minutes", 15), 1, 1440),
                TimeUnit.MINUTES).build();
    }

    CompletableFuture<Map<UUID, Texture>> load(List<MenuEntry> players, int timeoutMillis) {
        final Map<UUID, Texture> found = new ConcurrentHashMap<>();
        final var futures = players.stream().map(player -> fetch(player).thenAccept(
                texture -> texture.ifPresent(t -> found.put(player.id(), t)))).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(futures).completeOnTimeout(null, timeoutMillis, TimeUnit.MILLISECONDS)
                .exceptionally(e -> null).thenApply(ignored -> Map.copyOf(found));
    }

    private synchronized CompletableFuture<Optional<Texture>> fetch(MenuEntry player) {
        final Optional<Texture> cached = cache.getIfPresent(player.id());
        if (cached != null) return CompletableFuture.completedFuture(cached);
        if (closed) return CompletableFuture.completedFuture(Optional.empty());
        try {
            final var future = pending.computeIfAbsent(player.id(), id -> CompletableFuture.supplyAsync(() -> {
                Optional<Texture> texture;
                try {
                    texture = SkinsRestorerProvider.get().getPlayerStorage()
                            .getSkinForPlayer(player.id(), player.name(), onlineMode)
                            .flatMap(p -> Texture.decode(p.getValue()));
                } catch (Exception | LinkageError error) {
                    texture = Optional.empty();
                }
                synchronized (this) { if (!closed) cache.put(player.id(), texture); }
                return texture;
            }, executor));
            future.whenComplete((value, error) -> pending.remove(player.id(), future));
            return future;
        } catch (RejectedExecutionException ignored) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        pending.values().forEach(f -> f.cancel(false));
        pending.clear();
        executor.shutdownNow();
        cache.invalidateAll();
    }

    record Texture(String url, boolean slim) {
        static Optional<Texture> decode(String value) {
            try {
                final JsonObject skin = JsonParser.parseString(new String(Base64.getDecoder().decode(value),
                        StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("textures").getAsJsonObject("SKIN");
                final URI url = URI.create(skin.get("url").getAsString());
                if (!"textures.minecraft.net".equalsIgnoreCase(url.getHost())
                        || !("https".equals(url.getScheme()) || "http".equals(url.getScheme()))) return Optional.empty();
                return Optional.of(new Texture(url.toString(), skin.has("metadata")
                        && "slim".equals(skin.getAsJsonObject("metadata").get("model").getAsString())));
            } catch (RuntimeException error) {
                return Optional.empty();
            }
        }

        void apply(PlayerProfile profile) {
            try {
                final PlayerTextures textures = profile.getTextures();
                textures.setSkin(URI.create(url).toURL(), slim ? PlayerTextures.SkinModel.SLIM : PlayerTextures.SkinModel.CLASSIC);
                profile.setTextures(textures);
            } catch (Exception ignored) { }
        }
    }
}
