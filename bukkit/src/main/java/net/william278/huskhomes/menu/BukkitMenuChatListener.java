/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

public final class BukkitMenuChatListener implements Listener {
    private final BukkitMenuManager menus;
    public BukkitMenuChatListener(BukkitMenuManager menus) { this.menus = menus; }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        if (menus.acceptInput(event.getPlayer().getUniqueId(), event.getMessage())) event.setCancelled(true);
    }
}
