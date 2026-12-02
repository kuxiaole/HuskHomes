/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Remains registered across menu reloads until old inventories close on their owning regions. */
public final class MenuInventoryGuard implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void click(InventoryClickEvent event) {
        if (event.getInventory().getHolder() instanceof MenuView) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void drag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuView) event.setCancelled(true);
    }
}
