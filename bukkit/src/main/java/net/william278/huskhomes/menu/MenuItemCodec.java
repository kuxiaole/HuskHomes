/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import net.william278.huskhomes.database.MenuDataStore;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Invoked only on the viewer's owner thread. Paper overrides this with native NBT serialization. */
public class MenuItemCodec {
    public String encode(ItemStack item) {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("icon", item);
        return "yaml:" + Base64.getEncoder().encodeToString(yaml.saveToString().getBytes(StandardCharsets.UTF_8));
    }

    public ItemStack decode(String encoded) {
        if (encoded == null || encoded.length() > MenuDataStore.MAX_ICON_LENGTH || !encoded.startsWith("yaml:")) return null;
        try {
            final YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(Base64.getDecoder().decode(encoded.substring(5)), StandardCharsets.UTF_8));
            return yaml.getItemStack("icon");
        } catch (InvalidConfigurationException | IllegalArgumentException error) {
            return null;
        }
    }
}
