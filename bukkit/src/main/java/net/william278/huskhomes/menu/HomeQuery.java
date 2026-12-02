/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.ChatColor;

import java.util.List;
import java.util.Locale;

record HomeQuery(String search, String server) {
    static final HomeQuery ALL = new HomeQuery("", null);

    List<MenuEntry> apply(List<MenuEntry> entries) {
        final String needle = plain(search);
        return entries.stream().filter(entry -> server == null || server.equalsIgnoreCase(entry.server()))
                .filter(entry -> plain(entry.name()).contains(needle)).toList();
    }

    private static String plain(String value) {
        return ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', value)).toLowerCase(Locale.ROOT);
    }
}
