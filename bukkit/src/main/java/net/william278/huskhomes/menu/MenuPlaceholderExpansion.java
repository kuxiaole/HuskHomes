/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

final class MenuPlaceholderExpansion extends PlaceholderExpansion {
    private final BukkitMenuManager manager;
    private final String version;

    MenuPlaceholderExpansion(BukkitMenuManager manager, String version) {
        this.manager = manager;
        this.version = version;
    }

    @Override public @NotNull String getIdentifier() { return "cyuhuskhomes"; }
    @Override public @NotNull String getAuthor() { return "Cyu, HuskHomes contributors"; }
    @Override public @NotNull String getVersion() { return version; }
    @Override public boolean persist() { return true; }
    @Override public String onRequest(OfflinePlayer player, @NotNull String key) {
        return player == null ? "" : manager.placeholder(player.getUniqueId(), key);
    }
}
