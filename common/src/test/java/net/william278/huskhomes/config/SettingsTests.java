/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 *
 *  Copyright (c) William278 <will27528@gmail.com>
 *  Copyright (c) contributors
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package net.william278.huskhomes.config;

import de.exlll.configlib.YamlConfigurations;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.util.TransactionResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Settings Tests")
public class SettingsTests {

    @Test
    public void testQueueConfigUpgradeAndRoundTrip(@TempDir Path tempDir) throws IOException {
        final Path path = tempDir.resolve("rtp.yml");
        Files.writeString(path, "cross_server: true" + System.lineSeparator());
        final var properties = ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build();
        final Settings.RtpSettings loaded = YamlConfigurations.update(path, Settings.RtpSettings.class, properties);
        assertTrue(loaded.getQueue().isEnabled());
        assertEquals(32, loaded.getQueue().getSize());
        assertEquals(1, loaded.getQueue().getMaxConcurrentGenerations());
        assertFalse(loaded.isAutoCrossServer());
        assertTrue(loaded.isAvoidDominion());
        assertFalse(loaded.isDiagnostics());
        setField(loaded, "diagnostics", true);
        setField(loaded, "avoidDominion", false);
        setField(loaded.getQueue(), "size", 16);
        setField(loaded.getQueue(), "enabled", false);
        YamlConfigurations.save(path, Settings.RtpSettings.class, loaded, properties);
        final var roundTrip = YamlConfigurations.load(path, Settings.RtpSettings.class, properties);
        assertEquals(16, roundTrip.getQueue().getSize());
        assertFalse(roundTrip.getQueue().isEnabled());
        assertTrue(roundTrip.isDiagnostics());
        assertFalse(roundTrip.isAvoidDominion());
    }

    @Test
    @DisplayName("Existing Cross-Server Configs Default To Refreshing Vanish Updates")
    public void testUserListRefreshConfigUpgrade(@TempDir @NotNull Path tempDir) throws IOException {
        final Path path = tempDir.resolve("config.yml");
        Files.writeString(path, "cross_server:\n  enabled: true\n");

        final Settings loaded = YamlConfigurations.update(
                path, Settings.class, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build()
        );

        assertTrue(loaded.getCrossServer().isEnabled());
        assertEquals(10, loaded.getCrossServer().getUserListRefreshSeconds());
        assertTrue(Files.readString(path).contains("user_list_refresh_seconds: 10"));
    }

    @Test
    @DisplayName("Automatic Cross-Server RTP Is Disabled By Default")
    public void testAutomaticCrossServerRtpDefault() {
        assertFalse(new Settings.RtpSettings().isAutoCrossServer());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("Automatic Cross-Server RTP Setting Round Trips")
    public void testAutomaticCrossServerRtpSerialization(boolean automatic, @TempDir @NotNull Path tempDir)
            throws IOException {
        final Settings.RtpSettings rtp = new Settings.RtpSettings();
        setField(rtp, "crossServer", true);
        setField(rtp, "autoCrossServer", automatic);
        final Path path = tempDir.resolve("rtp.yml");
        YamlConfigurations.save(path, Settings.RtpSettings.class, rtp, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build());
        final Settings.RtpSettings loaded = YamlConfigurations.load(
                path, Settings.RtpSettings.class, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build()
        );

        assertTrue(loaded.isCrossServer());
        assertEquals(automatic, loaded.isAutoCrossServer());
        assertTrue(Files.readString(path).contains("auto_cross_server: " + automatic));
    }

    @Test
    @DisplayName("Existing RTP Configs Default To Local Server Selection")
    public void testAutomaticCrossServerRtpConfigUpgrade(@TempDir @NotNull Path tempDir) throws IOException {
        final Path path = tempDir.resolve("rtp.yml");
        Files.writeString(path, "cross_server: true\n");
        final Settings.RtpSettings loaded = YamlConfigurations.update(
                path, Settings.RtpSettings.class, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build()
        );

        assertTrue(loaded.isCrossServer());
        assertFalse(loaded.isAutoCrossServer());
        assertTrue(Files.readString(path).contains("auto_cross_server: false"));
    }

    @Test
    @DisplayName("Test Per-World RTP Regions")
    public void testPerWorldRtpRegions() {
        final Settings.RtpSettings rtp = new Settings.RtpSettings();
        final Settings.RtpSettings.RtpRadius fallback = radius(500, 5000);
        final Settings.RtpSettings.RtpRadius nether = radius(100, 1500);

        setField(rtp, "region", fallback);
        setField(rtp, "worldRegions", Map.of("MINECRAFT:WORLD_NETHER", nether));

        assertSame(nether, rtp.getRegion(World.from("world_nether")));
        assertSame(nether, rtp.getRegion(World.from("minecraft:world_nether")));
        assertSame(fallback, rtp.getRegion(World.from("world")));
    }

    @Test
    @DisplayName("Test Per-World RTP Economy Costs")
    public void testPerWorldRtpEconomyCosts() {
        final Settings.EconomySettings economy = new Settings.EconomySettings();
        setField(economy, "enabled", true);
        setField(economy, "economyCosts", Map.of(TransactionResolver.Action.RANDOM_TELEPORT, 25d));
        setField(economy, "randomTeleportWorldCosts", Map.of("WORLD_NETHER", 75d));

        assertEquals(Optional.of(75d), economy.getCost(
                TransactionResolver.Action.RANDOM_TELEPORT, World.from("minecraft:world_nether")
        ));
        assertEquals(Optional.of(25d), economy.getCost(
                TransactionResolver.Action.RANDOM_TELEPORT, World.from("world")
        ));
        assertEquals(Optional.of(25d), economy.getCost(TransactionResolver.Action.RANDOM_TELEPORT));
    }

    @Test
    @DisplayName("Test Per-World RTP Settings Serialization")
    public void testPerWorldRtpSettingsSerialization(@TempDir @NotNull Path tempDir) {
        final Settings.RtpSettings rtp = new Settings.RtpSettings();
        setField(rtp, "worldRegions", Map.of("world_nether", radius(100, 1500)));

        final Path path = tempDir.resolve("rtp.yml");
        YamlConfigurations.save(path, Settings.RtpSettings.class, rtp, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build());
        final Settings.RtpSettings loaded = YamlConfigurations.load(
                path, Settings.RtpSettings.class, ConfigProvider.YAML_CONFIGURATION_PROPERTIES.build()
        );

        assertEquals(100, loaded.getRegion(World.from("world_nether")).getMin());
        assertEquals(1500, loaded.getRegion(World.from("world_nether")).getMax());
    }

    @NotNull
    private static Settings.RtpSettings.RtpRadius radius(int min, int max) {
        final Settings.RtpSettings.RtpRadius radius = new Settings.RtpSettings.RtpRadius();
        setField(radius, "min", min);
        setField(radius, "max", max);
        return radius;
    }

    private static void setField(@NotNull Object target, @NotNull String name, @Nullable Object value) {
        try {
            final Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            fail("Failed to set field " + name, e);
        }
    }

}
