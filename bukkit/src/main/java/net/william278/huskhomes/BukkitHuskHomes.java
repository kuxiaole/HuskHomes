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

package net.william278.huskhomes;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.platform.AudienceProvider;
import net.kyori.adventure.platform.bukkit.BukkitAudiences;
import net.william278.desertwell.util.Version;
import net.william278.huskhomes.api.HuskHomesAPI;
import net.william278.huskhomes.command.BukkitCommand;
import net.william278.huskhomes.command.Command;
import net.william278.huskhomes.config.Locales;
import net.william278.huskhomes.config.Server;
import net.william278.huskhomes.config.Settings;
import net.william278.huskhomes.config.Spawn;
import net.william278.huskhomes.database.Database;
import net.william278.huskhomes.event.BukkitEventDispatcher;
import net.william278.huskhomes.hook.BukkitHookProvider;
import net.william278.huskhomes.hook.Hook;
import net.william278.huskhomes.listener.BukkitEventListener;
import net.william278.huskhomes.listener.EventListener;
import net.william278.huskhomes.manager.Manager;
import net.william278.huskhomes.menu.BukkitMenuChatListener;
import net.william278.huskhomes.menu.BukkitMenuManager;
import net.william278.huskhomes.menu.MenuCommand;
import net.william278.huskhomes.network.Broker;
import net.william278.huskhomes.network.PluginMessageBroker;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.random.RandomTeleportEngine;
import net.william278.huskhomes.random.RtpSearch;
import net.william278.huskhomes.user.*;
import net.william278.huskhomes.util.BukkitSavePositionProvider;
import net.william278.huskhomes.util.BukkitPaperCompat;
import net.william278.huskhomes.util.BukkitTask;
import net.william278.huskhomes.util.Task;
import net.william278.huskhomes.util.UnsafeBlocks;
import net.william278.toilet.BukkitToilet;
import net.william278.toilet.Toilet;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.java.JavaPluginLoader;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import space.arim.morepaperlib.MorePaperLib;
import space.arim.morepaperlib.scheduling.AsynchronousScheduler;
import space.arim.morepaperlib.scheduling.AttachedScheduler;
import space.arim.morepaperlib.scheduling.GracefulScheduling;
import space.arim.morepaperlib.scheduling.RegionalScheduler;
import space.arim.morepaperlib.scheduling.ScheduledTask;

import java.io.File;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

@Getter
@NoArgsConstructor
public class BukkitHuskHomes extends JavaPlugin implements HuskHomes, BukkitTask.Supplier, BukkitEventDispatcher,
        PluginMessageListener, BukkitHookProvider, BukkitSavePositionProvider, BukkitUserProvider {

    private AudienceProvider audiences;
    private AsynchronousScheduler asyncScheduler;
    private RegionalScheduler regionalScheduler;
    private MorePaperLib morePaperLib;
    private Toilet toilet;
    private static boolean folia;
    private volatile boolean stopping;

    public boolean guildTeleport(org.bukkit.entity.Player viewer, String server, String world,
                                 double x, double y, double z, float yaw, float pitch) {
        if (stopping || (!server.equals(getServerName()) && !getSettings().getCrossServer().isEnabled())) return false;
        var destination = Position.at(x, y, z, yaw, pitch, World.from(world), server);
        return net.william278.huskhomes.teleport.Teleport.builder(this)
                .teleporter(getOnlineUser(viewer)).target(destination)
                .type(net.william278.huskhomes.teleport.Teleport.Type.GUILD)
                .buildAndComplete(true);
    }

    @Override
    @SuppressWarnings("unchecked")
    public java.util.concurrent.CompletionStage<Boolean> guildLanding(java.util.UUID player, Position target) {
        var service = getServer().getPluginManager().getPlugin("KUGuild");
        if (!stopping && service != null && service.isEnabled() && getServerName().equals(target.getServer())) {
            try {
                return (java.util.concurrent.CompletionStage<Boolean>) service.getClass()
                        .getMethod("landing", java.util.UUID.class, String.class, double.class, double.class, double.class)
                        .invoke(service, player, target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
            } catch (ReflectiveOperationException ex) {
                getLogger().warning("公会传送复核失败 " + ex.getClass().getSimpleName());
            }
        }
        return CompletableFuture.completedFuture(false);
    }
    private final Set<Task.Base> tasks = Sets.newConcurrentHashSet();
    private final Set<CompletableFuture<ChunkSnapshot>> snapshotRequests = Sets.newConcurrentHashSet();

    private final Set<SavedUser> savedUsers = Sets.newConcurrentHashSet();
    private final Set<UUID> currentlyOnWarmup = Sets.newConcurrentHashSet();
    private final Set<UUID> warmupDamagedUsers = Sets.newConcurrentHashSet();
    private final Map<UUID, OnlineUser> onlineUserMap = Maps.newConcurrentMap();
    private final Map<String, List<User>> globalUserList = Maps.newConcurrentMap();
    private final List<Command> commands = Lists.newArrayList();
    @Getter(lombok.AccessLevel.NONE)
    private volatile List<World> worldSnapshot = List.of();

    @Setter
    private volatile Set<Hook> hooks = Sets.newConcurrentHashSet();
    @Setter
    private volatile Settings settings;
    @Setter
    private volatile Locales locales;
    @Setter
    private Database database;
    @Setter
    private Manager manager;
    @Setter
    private EventListener eventListener;
    private volatile RandomTeleportEngine randomTeleportEngine;
    @Setter
    private volatile Spawn serverSpawn;
    @Setter
    private volatile UnsafeBlocks unsafeBlocks;
    @Setter
    @Nullable
    private Broker broker;
    @Setter
    @Nullable
    private volatile Server serverName;

    // Super constructor for unit testing
    @TestOnly
    protected BukkitHuskHomes(@NotNull JavaPluginLoader loader, @NotNull PluginDescriptionFile description,
                              @NotNull File dataFolder, @NotNull File file) {
        super(loader, description, dataFolder, file);
    }

    @Override
    public void onLoad() {
        this.load();
    }

    @Override
    public void onEnable() {
        this.stopping = false;
        this.morePaperLib = new MorePaperLib(this);
        folia = getScheduler().isUsingFolia();
        if (isFolia()) {
            refreshWorldSnapshot();
            getSyncScheduler().runAtFixedRate(this::refreshWorldSnapshot, 1L, 20L);
        }
        this.createAudiences();
        this.toilet = BukkitToilet.create(getDumpOptions());
        this.enable();
        this.loadCommands();
    }

    /**
     * Create the Adventure audience provider used on Spigot.
     * Paper overrides this as a no-op and uses the server's native Adventure instead.
     */
    protected void createAudiences() {
        this.audiences = BukkitAudiences.create(this);
    }

    @Override
    public synchronized void setRandomTeleportEngine(@NotNull RandomTeleportEngine engine) {
        if (randomTeleportEngine == engine) {
            return;
        }
        closeRandomTeleportEngine();
        randomTeleportEngine = engine;
        engine.start();
    }

    @Override
    public void onDisable() {
        this.stopping = true;
        this.cancelTasks();
        this.shutdown();
        this.snapshotRequests.forEach(future -> future.cancel(false));
        this.snapshotRequests.clear();
        this.worldSnapshot = List.of();
        this.onlineUserMap.clear();
        this.savedUsers.clear();
        this.globalUserList.clear();
        this.currentlyOnWarmup.clear();
        this.warmupDamagedUsers.clear();
        if (this.audiences != null) {
            this.audiences.close();
        }
    }

    @Override
    public void loadAPI() {
        HuskHomesAPI.register(this);
    }

    @Override
    public void loadMetrics() {
        try {
            final Metrics metrics = new Metrics(this, BSTATS_BUKKIT_PLUGIN_ID);
            metrics.addCustomChart(new SimplePie("bungee_mode",
                    () -> Boolean.toString(getSettings().getCrossServer().isEnabled()))
            );
            metrics.addCustomChart(new SimplePie("language",
                    () -> getSettings().getLanguage().toLowerCase())
            );
            metrics.addCustomChart(new SimplePie("database_type",
                    () -> getSettings().getDatabase().getType().getDisplayName())
            );
            metrics.addCustomChart(new SimplePie("using_economy",
                    () -> Boolean.toString(isUsingEconomy()))
            );
            metrics.addCustomChart(new SimplePie("using_map",
                    () -> Boolean.toString(getSettings().getMapHook().isEnabled()))
            );
            getBroker().ifPresent(broker -> metrics.addCustomChart(new SimplePie("messenger_type",
                    () -> settings.getCrossServer().getBrokerType().getDisplayName()
            )));
        } catch (Throwable e) {
            log(Level.WARNING, "Failed to register plugin metrics", e);
        }
    }

    // Register the event listener
    @Override
    @NotNull
    public BukkitEventListener createListener() {
        return new BukkitEventListener(this);
    }

    @Override
    public void disablePlugin() {
        log(Level.INFO, "Disabling HuskHomes...");
        getServer().getPluginManager().disablePlugin(this);
    }

    @NotNull
    @Override
    public Version getPluginVersion() {
        return Version.fromString(getDescription().getVersion());
    }

    @Override
    @NotNull
    public String getServerType() {
        return String.format("%s/%s", getServer().getName(), getServer().getVersion());
    }

    @Override
    @NotNull
    public Version getMinecraftVersion() {
        return Version.fromString(getServer().getBukkitVersion());
    }

    @Override
    public Optional<Broker> getBroker() {
        return Optional.ofNullable(broker);
    }

    @Override
    public void closeBroker() {
        if (broker != null) {
            broker.close();
        }
    }

    @Override
    @NotNull
    public ConsoleUser getConsole() {
        return new ConsoleUser(audiences.console());
    }

    @NotNull
    @Override
    public Audience getAudience(@NotNull UUID user) {
        return audiences.player(user);
    }

    @Override
    public void setWorldSpawn(@NotNull Position position) {
        final org.bukkit.Location location = Adapter.adapt(position);
        getScheduler().regionSpecificScheduler(location).run(() -> {
            if (!stopping) {
                Objects.requireNonNull(location.getWorld()).setSpawnLocation(location);
            }
        });
    }

    public boolean isFolia() {
        return folia;
    }

    public boolean isOnPlayerThread(@NotNull Player player) {
        return Bukkit.isPrimaryThread();
    }

    @Nullable
    public org.bukkit.Location getRespawnLocation(@NotNull Player player) {
        return player.getBedSpawnLocation();
    }

    public void teleportAsync(@NotNull Player player, @NotNull org.bukkit.Location location) {
        BukkitPaperCompat.teleportAsync(player, location);
    }

    @NotNull
    protected CompletableFuture<Chunk> getChunkAtAsync(@NotNull org.bukkit.Location location) {
        return BukkitPaperCompat.getChunkAtAsync(this, Objects.requireNonNull(location.getWorld()), location);
    }

    @NotNull
    public CompletableFuture<ChunkSnapshot> getChunkSnapshot(@NotNull org.bukkit.Location location) {
        return getChunkSnapshot(location, null);
    }

    @NotNull
    public CompletableFuture<ChunkSnapshot> getChunkSnapshot(@NotNull org.bukkit.Location location,
                                                              @Nullable RtpSearch search) {
        final CompletableFuture<ChunkSnapshot> future = new CompletableFuture<>();
        snapshotRequests.add(future);
        future.whenComplete((snapshot, error) -> snapshotRequests.remove(future));
        if (stopping || (search != null && !search.active())) {
            future.cancel(false);
            return future;
        }
        final org.bukkit.Location target = location.clone();
        try {
            if (search != null) search.stage("chunk-load");
            getChunkAtAsync(target).whenComplete((chunk, error) -> {
                if (search != null) search.completed("chunk-load", error);
                if (error != null) {
                    future.completeExceptionally(error);
                    return;
                }
                if (stopping || future.isDone() || (search != null && !search.active())) {
                    future.cancel(false);
                    return;
                }
                try {
                    scheduleSnapshot(target, Objects.requireNonNull(chunk, "Chunk load returned no chunk"), search, future);
                } catch (Throwable e) {
                    future.completeExceptionally(e);
                }
            });
        } catch (Throwable e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    private void scheduleSnapshot(org.bukkit.Location target, Chunk chunk, @Nullable RtpSearch search,
                                  CompletableFuture<ChunkSnapshot> future) {
        if (search != null) search.stage("region-wait");
        final AtomicBoolean pending = new AtomicBoolean(true);
        final ScheduledTask task = getScheduler().regionSpecificScheduler(target).runDelayed(() -> {
            if (!pending.compareAndSet(true, false)) return;
            try {
                if (stopping || future.isDone() || (search != null && !search.active())) {
                    future.cancel(false);
                    return;
                }
                if (search != null) {
                    search.stage("snapshot");
                    if (!chunk.isLoaded() || chunk.getWorld() != target.getWorld()
                            || Bukkit.getWorld(chunk.getWorld().getUID()) != target.getWorld()) {
                        throw new IllegalStateException("RTP chunk or world unloaded before snapshot");
                    }
                }
                final ChunkSnapshot snapshot = chunk.getChunkSnapshot();
                if (search != null) search.completed("snapshot", null);
                future.complete(snapshot);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        }, 1L);
        // Native loading has finished. Only a still-queued region task can now be discarded.
        future.whenComplete((snapshot, failure) -> {
            if (pending.compareAndSet(true, false)) task.cancel();
        });
        if (search != null) search.cancelPending(future, () -> {
            if (pending.compareAndSet(true, false)) {
                try {
                    task.cancel();
                } finally {
                    future.cancel(false);
                }
            }
        });
    }

    @Override
    public void registerCommands(@NotNull List<Command> commands) {
        commands.stream().peek(this.commands::add)
                .map(c -> new BukkitCommand(c, getPlugin()))
                .forEach(BukkitCommand::register);
    }

    @Override
    public void loadCommands() {
        HuskHomes.super.loadCommands();
        MenuCommand.register(this);
    }

    public org.bukkit.event.Listener createMenuChatListener(BukkitMenuManager menus) {
        return new BukkitMenuChatListener(menus);
    }

    public net.william278.huskhomes.menu.MenuItemCodec createMenuItemCodec() {
        return new net.william278.huskhomes.menu.MenuItemCodec();
    }

    @Override
    public Optional<Spawn> getServerSpawn() {
        return Optional.ofNullable(serverSpawn);
    }

    @Override
    @NotNull
    public String getServerName() {
        return serverName != null ? serverName.getName() : "server";
    }

    @Override
    @NotNull
    public Path getConfigDirectory() {
        return getDataFolder().toPath();
    }

    @Override
    @NotNull
    public List<World> getWorlds() {
        if (isFolia() && morePaperLib != null && !getScheduler().isOnGlobalRegionThread()) {
            // Command workers and tab suggestions must not iterate the live world list.
            return worldSnapshot.stream().map(w -> World.from(w.getName(), w.getUuid(), w.getEnvironment())).toList();
        }
        return getServer().getWorlds().stream().map(Adapter::adapt).toList();
    }

    private void refreshWorldSnapshot() {
        if (!stopping) {
            worldSnapshot = getServer().getWorlds().stream().map(Adapter::adapt).toList();
        }
    }

    @Override
    public boolean isWorldLoaded(@NotNull World world) {
        return Adapter.adapt(world) != null;
    }

    @Override
    public void setupPluginMessagingChannels() {
        final String channelId = PluginMessageBroker.BUNGEE_CHANNEL_ID;
        getServer().getMessenger().registerIncomingPluginChannel(this, channelId, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, channelId);
    }

    @Override
    public void log(@NotNull Level level, @NotNull String message, @NotNull Throwable... exceptions) {
        if (exceptions.length > 0) {
            getLogger().log(level, message, exceptions[0]);
            return;
        }
        getLogger().log(level, message);
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte[] message) {
        if (broker != null && broker instanceof PluginMessageBroker pluginMessenger &&
            getSettings().getCrossServer().getBrokerType() == Broker.Type.PLUGIN_MESSAGE) {
            pluginMessenger.onReceive(channel, getOnlineUser(player), message);
        }
    }

    @NotNull
    public GracefulScheduling getScheduler() {
        return morePaperLib.scheduling();
    }

    @NotNull
    public AsynchronousScheduler getAsyncScheduler() {
        return asyncScheduler == null
                ? asyncScheduler = getScheduler().asyncScheduler() : asyncScheduler;
    }

    @NotNull
    public RegionalScheduler getSyncScheduler() {
        return regionalScheduler == null
                ? regionalScheduler = getScheduler().globalRegionalScheduler() : regionalScheduler;
    }

    @NotNull
    public AttachedScheduler getUserSyncScheduler(@NotNull OnlineUser user) {
        return getScheduler().entitySpecificScheduler(((BukkitUser) user).getPlayer());
    }

    @Override
    public void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Override
    @NotNull
    public BukkitHuskHomes getPlugin() {
        return this;
    }

    public static class Adapter {

        @NotNull
        public static Location adapt(@NotNull org.bukkit.Location location) {
            return Position.at(
                    location.getX(), location.getY(), location.getZ(),
                    location.getYaw(), location.getPitch(),
                    adapt(Objects.requireNonNull(location.getWorld(), "Location world is null"))
            );
        }

        @NotNull
        public static Position adapt(@NotNull org.bukkit.Location location, @NotNull String server) {
            return Position.at(adapt(location), server);
        }

        @NotNull
        public static org.bukkit.Location adapt(@NotNull Location position) {
            return new org.bukkit.Location(
                    adapt(position.getWorld()),
                    position.getX(), position.getY(), position.getZ(),
                    position.getYaw(), position.getPitch()
            );
        }

        @Nullable
        public static org.bukkit.World adapt(@NotNull World world) {
            return Optional.ofNullable(Bukkit.getWorld(world.getUuid()))
                    .or(() -> Optional.ofNullable(Bukkit.getWorld(world.getName())))
                    .orElse(null);
        }

        @NotNull
        public static World adapt(@NotNull org.bukkit.World world) {
            return World.from(
                    world.getName(),
                    world.getUID(),
                    World.Environment.match(world.getEnvironment().name())
            );
        }

    }
}
