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

import net.kyori.adventure.audience.Audience;
import net.william278.huskhomes.listener.PaperEventListener;
import net.william278.huskhomes.listener.PaperMenuChatListener;
import net.william278.huskhomes.menu.BukkitMenuManager;
import net.william278.huskhomes.user.ConsoleUser;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public class PaperHuskHomes extends BukkitHuskHomes {

    @Override
    public net.william278.huskhomes.menu.MenuItemCodec createMenuItemCodec() {
        return new net.william278.huskhomes.menu.MenuItemCodec() {
            @Override
            public String encode(org.bukkit.inventory.ItemStack item) {
                return "nbt:" + java.util.Base64.getEncoder().encodeToString(item.serializeAsBytes());
            }

            @Override
            public org.bukkit.inventory.ItemStack decode(String encoded) {
                if (encoded == null || encoded.length() > net.william278.huskhomes.database.MenuDataStore.MAX_ICON_LENGTH) return null;
                if (!encoded.startsWith("nbt:")) return super.decode(encoded);
                try {
                    return org.bukkit.inventory.ItemStack.deserializeBytes(java.util.Base64.getDecoder().decode(encoded.substring(4)));
                } catch (RuntimeException error) { return null; }
            }
        };
    }

    @Override
    public org.bukkit.event.Listener createMenuChatListener(BukkitMenuManager menus) {
        return new PaperMenuChatListener(menus);
    }

    @Override
    public boolean isOnPlayerThread(@NotNull Player player) {
        return isFolia() ? Bukkit.isOwnedByCurrentRegion(player) : Bukkit.isPrimaryThread();
    }

    @Nullable
    @Override
    public Location getRespawnLocation(@NotNull Player player) {
        return player.getRespawnLocation(false);
    }

    @Override
    public void teleportAsync(@NotNull Player player, @NotNull Location location) {
        player.teleportAsync(location, PlayerTeleportEvent.TeleportCause.PLUGIN)
                .exceptionally(error -> {
                    log(Level.WARNING, "Failed to teleport player asynchronously", error);
                    return false;
                });
    }

    @NotNull
    @Override
    protected CompletableFuture<Chunk> getChunkAtAsync(@NotNull Location location) {
        return Objects.requireNonNull(location.getWorld()).getChunkAtAsync(location);
    }

    @Override
    @NotNull
    public PaperEventListener createListener() {
        return new PaperEventListener(this);
    }

    @Override
    protected void createAudiences() {
        // Paper provides Adventure natively; do not create adventure-platform-bukkit audiences.
    }

    @NotNull
    @Override
    public ConsoleUser getConsole() {
        return new ConsoleUser(getServer().getConsoleSender());
    }

    @NotNull
    @Override
    public Audience getAudience(@NotNull UUID user) {
        final Player player = getServer().getPlayer(user);
        return player == null || !player.isOnline() ? Audience.empty() : player;
    }
}
