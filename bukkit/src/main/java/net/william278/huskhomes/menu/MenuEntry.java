/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import net.william278.huskhomes.position.Home;
import net.william278.huskhomes.position.SavedPosition;
import net.william278.huskhomes.config.Locales;

import java.util.Map;
import java.util.UUID;

/** Immutable data passed from database/network snapshots to the viewer's region. */
public record MenuEntry(UUID id, String name, String description, String world, String server,
                        int x, int y, int z, boolean publicHome) {
    public static MenuEntry position(SavedPosition position) {
        return new MenuEntry(position.getUuid(), position.getMeta().getName(), position.getMeta().getDescription(),
                position.getWorld().getName(), position.getServer(), (int) Math.floor(position.getX()),
                (int) Math.floor(position.getY()), (int) Math.floor(position.getZ()),
                position instanceof Home home && home.isPublic());
    }

    public static MenuEntry player(UUID uuid, String name, String server) {
        return new MenuEntry(uuid, name, "", "", server, 0, 0, 0, false);
    }

    public Map<String, String> values(String noDescription) {
        return Map.of("player", name, "warp", name, "home_name", name, "server", server, "world", world,
                "description", description.isBlank() ? noDescription : description,
                "privacy", publicHome ? "公共" : "私有", "x", Integer.toString(x),
                "y", Integer.toString(y), "z", Integer.toString(z));
    }

    public String safeIdentifier() {
        return Locales.escapeText(name).equals(name) ? name : id.toString();
    }
}
