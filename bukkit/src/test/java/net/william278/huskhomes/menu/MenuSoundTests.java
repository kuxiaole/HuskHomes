/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.Registry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MenuSoundTests {
    @ParameterizedTest
    @CsvSource({
            "UI_BUTTON_CLICK,minecraft:ui.button.click",
            "ENTITY_EXPERIENCE_ORB_PICKUP,minecraft:entity.experience_orb.pickup",
            "ENTITY_ENDERMAN_TELEPORT,minecraft:entity.enderman.teleport",
            "BLOCK_NOTE_BLOCK_BASS,minecraft:block.note_block.bass",
            "minecraft:ui.button.click,minecraft:ui.button.click",
            "ui.button.click,minecraft:ui.button.click",
            "custom:menu.click,custom:menu.click"
    })
    void legacyAndNamespacedSoundsUseCorrectRegistryKeys(String input, String expected) {
        assertEquals(expected, new MenuSounds(Registry.SOUNDS).resolve(input));
    }
}
