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

package net.william278.huskhomes.user;

import net.kyori.adventure.key.InvalidKeyException;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.network.PluginMessageBroker;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.teleport.TeleportationException;
import net.william278.huskhomes.util.Task;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Bukkit's implementation of an {@link OnlineUser}.
 */
public class BukkitUser extends OnlineUser {

    private static final String VANISHED_META_KEY = "vanished";
    private static final Method SEND_RICH_MESSAGE = getSendRichMessageMethod();
    private final NamespacedKey INVULNERABLE_KEY = new NamespacedKey((BukkitHuskHomes) plugin, "invulnerable");
    private final Player bukkitPlayer;
    private volatile Snapshot snapshot;
    private Task.Repeating snapshotTask;
    private int snapshotTicks;

    private BukkitUser(@NotNull Player bukkitPlayer, @NotNull BukkitHuskHomes plugin) {
        super(bukkitPlayer.getUniqueId(), bukkitPlayer.getName(), plugin);
        this.bukkitPlayer = bukkitPlayer;
        if (plugin.isFolia()) {
            if (!plugin.isOnPlayerThread(bukkitPlayer)) {
                throw new IllegalStateException("Player adapters must be created on the owning region");
            }
            refreshSnapshot();
            this.snapshotTask = plugin.getRepeatingTask(() -> {
                if (plugin.getOnlineUserMap().get(getUuid()) != this) {
                    snapshotTask.cancel();
                    return;
                }
                refreshSnapshot();
            }, this, 1L);
            snapshotTask.run();
        }
    }

    @NotNull
    @ApiStatus.Internal
    public static BukkitUser adapt(@NotNull Player player, @NotNull BukkitHuskHomes plugin) {
        return new BukkitUser(player, plugin);
    }

    @NotNull
    public Player getPlayer() {
        return bukkitPlayer;
    }

    @Override
    public Position getPosition() {
        if (useSnapshot()) {
            return copyPosition(snapshot.position());
        }
        return BukkitHuskHomes.Adapter.adapt(bukkitPlayer.getLocation(), plugin.getServerName());
    }

    @Override
    public Optional<Position> getBedSpawnPosition() {
        if (useSnapshot()) {
            return snapshot.bedSpawn().map(BukkitUser::copyPosition);
        }
        return Optional.ofNullable(((BukkitHuskHomes) plugin).getRespawnLocation(bukkitPlayer))
                .map(loc -> BukkitHuskHomes.Adapter.adapt(loc, plugin.getServerName()));
    }

    @Override
    public double getHealth() {
        if (useSnapshot()) {
            return snapshot.health();
        }
        return bukkitPlayer.getHealth();
    }

    @Override
    public boolean isPermissionSet(@NotNull String node) {
        return bukkitPlayer.isPermissionSet(node);
    }

    @Override
    public boolean hasPermission(@NotNull String node) {
        return bukkitPlayer.hasPermission(node);
    }

    @Override
    @NotNull
    public Map<String, Boolean> getPermissions() {
        if (useSnapshot()) {
            return snapshot.permissions();
        }
        return bukkitPlayer.getEffectivePermissions().stream()
                .collect(Collectors.toMap(
                        PermissionAttachmentInfo::getPermission,
                        PermissionAttachmentInfo::getValue, (a, b) -> b
                ));
    }

    @Override
    public void sendMessage(@NotNull Component component) {
        runOnPlayerThread(() -> getAudience().sendMessage(component));
    }

    @Override
    public void sendTitle(@NotNull Component message, boolean subTitle) {
        runOnPlayerThread(() -> super.sendTitle(message, subTitle));
    }

    @Override
    public void sendActionBar(@NotNull Component message) {
        runOnPlayerThread(() -> super.sendActionBar(message));
    }

    @Override
    public void sendRichMessage(@NotNull String message) {
        runOnPlayerThread(() -> {
            if (SEND_RICH_MESSAGE != null) {
                try {
                    SEND_RICH_MESSAGE.invoke(bukkitPlayer, message);
                    return;
                } catch (ReflectiveOperationException ignored) {
                }
            }
            getAudience().sendMessage(plugin.getLocales().format(message));
        });
    }

    @Override
    public void sendTranslatableMessage(@NotNull String translationKey) {
        runOnPlayerThread(() -> super.sendTranslatableMessage(translationKey));
    }

    @Override
    public void playSound(@NotNull String soundEffect) throws IllegalArgumentException {
        final Sound sound;
        try {
            sound = Sound.sound(Key.key(soundEffect), Sound.Source.PLAYER, 1.0f, 1.0f);
        } catch (InvalidKeyException e) {
            throw new IllegalArgumentException("Invalid sound effect name: " + soundEffect);
        }
        runOnPlayerThread(() -> getAudience().playSound(sound, Sound.Emitter.self()));
    }

    private void runOnPlayerThread(@NotNull Runnable runnable) {
        final BukkitHuskHomes bukkitPlugin = (BukkitHuskHomes) plugin;
        if (bukkitPlugin.isStopping()) {
            return;
        }
        if (bukkitPlugin.isOnPlayerThread(bukkitPlayer)) {
            runnable.run();
            return;
        }
        bukkitPlugin.runSync(runnable, this);
    }

    private boolean useSnapshot() {
        final BukkitHuskHomes bukkitPlugin = (BukkitHuskHomes) plugin;
        return bukkitPlugin.isFolia() && !bukkitPlugin.isOnPlayerThread(bukkitPlayer);
    }

    private static Position copyPosition(@NotNull Position position) {
        final net.william278.huskhomes.position.World world = position.getWorld();
        return Position.at(position.getX(), position.getY(), position.getZ(), position.getYaw(), position.getPitch(),
                net.william278.huskhomes.position.World.from(world.getName(), world.getUuid(), world.getEnvironment()),
                position.getServer());
    }

    private void refreshSnapshot() {
        // Permissions and the respawn point change less often than movement state.
        final boolean refreshPermissions = snapshot == null || snapshotTicks++ % 20 == 0;
        snapshot = new Snapshot(
                getPosition(),
                refreshPermissions ? getBedSpawnPosition() : snapshot.bedSpawn(),
                getHealth(), isMoving(), isVanished(), hasInvulnerability(),
                refreshPermissions ? Map.copyOf(getPermissions()) : snapshot.permissions()
        );
    }

    private record Snapshot(Position position, Optional<Position> bedSpawn, double health,
                            boolean moving, boolean vanished, boolean invulnerable,
                            Map<String, Boolean> permissions) {
    }

    private static Method getSendRichMessageMethod() {
        try {
            return Class.forName("org.bukkit.command.CommandSender").getMethod("sendRichMessage", String.class);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    @Override
    public CompletableFuture<Void> dismount() {
        final CompletableFuture<Void> future = new CompletableFuture<>();
        plugin.runSync(() -> {
            bukkitPlayer.leaveVehicle();
            bukkitPlayer.eject();
            future.complete(null);
        }, this);
        return future;
    }

    @Override
    public void teleportLocally(@NotNull Location target, boolean async) throws TeleportationException {
        // Ensure the location is valid (world exists, coordinates are within the world border)
        final org.bukkit.Location location = BukkitHuskHomes.Adapter.adapt(target);
        if (location.getWorld() == null) {
            throw new TeleportationException(TeleportationException.Type.WORLD_NOT_FOUND, plugin);
        }
        if (!location.getWorld().getWorldBorder().isInside(location)) {
            throw new TeleportationException(TeleportationException.Type.ILLEGAL_TARGET_COORDINATES, plugin);
        }

        plugin.runSync(() -> {
            bukkitPlayer.leaveVehicle();
            bukkitPlayer.eject();
            bukkitPlayer.setFallDistance(0f);
            if (async || ((BukkitHuskHomes) plugin).isFolia()) {
                ((BukkitHuskHomes) plugin).teleportAsync(bukkitPlayer, location);
                return;
            }
            bukkitPlayer.teleport(location, PlayerTeleportEvent.TeleportCause.PLUGIN);
        }, this);
    }

    @Override
    public boolean isMoving() {
        if (useSnapshot()) {
            return snapshot.moving();
        }
        return bukkitPlayer.getVelocity().length() >= 0.1;
    }

    @Override
    public void sendPluginMessage(byte[] message) {
        final byte[] payload = message.clone();
        runOnPlayerThread(() -> bukkitPlayer.sendPluginMessage(
                (BukkitHuskHomes) plugin, PluginMessageBroker.BUNGEE_CHANNEL_ID, payload));
    }

    @Override
    public boolean isVanished() {
        if (useSnapshot()) {
            return snapshot.vanished();
        }
        return bukkitPlayer.hasMetadata(VANISHED_META_KEY) && bukkitPlayer.getMetadata(VANISHED_META_KEY).stream()
                .map(MetadataValue::asBoolean).findFirst().orElse(false);
    }

    @Override
    public boolean hasInvulnerability() {
        if (useSnapshot()) {
            return snapshot.invulnerable();
        }
        return markedAsInvulnerable || bukkitPlayer.getPersistentDataContainer()
                .has(INVULNERABLE_KEY, PersistentDataType.INTEGER);
    }

    @Override
    public void handleInvulnerability() {
        final long invulnerableTicks = 20L * plugin.getSettings().getGeneral().getTeleportInvulnerabilityTime();
        if (invulnerableTicks <= 0) {
            return;
        }
        runOnPlayerThread(() -> {
            markedAsInvulnerable = true;
            bukkitPlayer.getPersistentDataContainer().set(INVULNERABLE_KEY, PersistentDataType.INTEGER, 1);
            bukkitPlayer.setInvulnerable(true);
            plugin.runSyncDelayed(this::removeInvulnerabilityIfPermitted, this, invulnerableTicks);
        });
    }

    @Override
    public void removeInvulnerabilityIfPermitted() {
        runOnPlayerThread(() -> {
            if (this.hasInvulnerability()) {
                bukkitPlayer.setInvulnerable(false);
            }
            bukkitPlayer.getPersistentDataContainer().remove(INVULNERABLE_KEY);
            markedAsInvulnerable = false;
        });
    }

    /**
     * Check if the teleporter can teleport.
     *
     * @return true if the teleport may complete.
     */
    @Override
    public boolean isValid() {
        return getHealth() > 0;
    }
}
