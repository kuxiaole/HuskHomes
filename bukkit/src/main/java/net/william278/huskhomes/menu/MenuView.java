/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class MenuView implements InventoryHolder {
    enum Kind { TPA, WARPS, HOMES, DETAIL, SERVERS }
    record Button(List<String> actions, MenuEntry entry) { }
    final BukkitMenuManager manager;
    final UUID viewer;
    final Kind kind;
    final int page;
    final int pages;
    final List<MenuEntry> entries;
    final MenuEntry home;
    final Map<Integer, Button> buttons;
    final AtomicBoolean busy = new AtomicBoolean();
    Inventory inventory;

    MenuView(BukkitMenuManager manager, UUID viewer, Kind kind, int page, int pages, List<MenuEntry> entries,
             MenuEntry home, Map<Integer, Button> buttons) {
        this.manager = manager;
        this.viewer = viewer;
        this.kind = kind;
        this.page = page;
        this.pages = pages;
        this.entries = List.copyOf(entries);
        this.home = home;
        this.buttons = Map.copyOf(buttons);
    }

    @NotNull
    @Override
    public Inventory getInventory() { return inventory; }

    static int pages(int count, int size) { return Math.max(1, (count + size - 1) / size); }
    static int page(int requested, int count, int size) {
        return MenuConfiguration.clamp(requested, 0, pages(count, size) - 1);
    }
}
