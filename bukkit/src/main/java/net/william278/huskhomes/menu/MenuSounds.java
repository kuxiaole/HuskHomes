/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Resolves legacy config names without binding to the old Sound enum ABI. */
final class MenuSounds {
    private final Map<String, String> legacyKeys;

    MenuSounds(Iterable<? extends Keyed> sounds) {
        final Map<String, String> keys = new HashMap<>();
        for (Keyed sound : sounds) {
            final NamespacedKey key = sound.getKey();
            if (key.getNamespace().equals(NamespacedKey.MINECRAFT)) {
                keys.put(key.getKey().replace('.', '_').toUpperCase(Locale.ROOT), key.toString());
            }
        }
        legacyKeys = Map.copyOf(keys);
    }

    String resolve(String name) {
        final String legacy = legacyKeys.get(name);
        if (legacy != null) return legacy;
        final NamespacedKey key = NamespacedKey.fromString(name);
        if (key == null) throw new IllegalArgumentException("Invalid sound: " + name);
        return key.toString();
    }
}
