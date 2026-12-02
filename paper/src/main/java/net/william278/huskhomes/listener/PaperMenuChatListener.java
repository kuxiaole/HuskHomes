/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.listener;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.william278.huskhomes.menu.BukkitMenuManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

public final class PaperMenuChatListener implements Listener {
    private final BukkitMenuManager menus;
    public PaperMenuChatListener(BukkitMenuManager menus) { this.menus = menus; }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        if (menus.acceptInput(event.getPlayer().getUniqueId(), PlainTextComponentSerializer.plainText().serialize(event.message()))) {
            event.setCancelled(true);
        }
    }
}
