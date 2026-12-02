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

package net.william278.huskhomes;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.user.BukkitUser;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class BukkitUserSnapshotTests {

    @AfterEach
    public void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    public void offOwnerReadsUseDetachedSnapshots() {
        final ServerMock server = MockBukkit.mock();
        server.addSimpleWorld("world");
        final SnapshotPlugin plugin = MockBukkit.loadWith(SnapshotPlugin.class,
                new PluginDescriptionFile("HuskHomes", "4.11-test", SnapshotPlugin.class.getName()));
        final PlayerMock player = server.addPlayer();
        final BukkitUser user = plugin.getOnlineUser(player);
        final Position original = user.getPosition();
        final double originalHealth = user.getHealth();
        player.teleport(new Location(server.getWorld("world"), 32, 80, 48));
        player.setHealth(7);

        plugin.ownerContext = false;
        try {
            final Position detached = user.getPosition();
            assertEquals(original.getX(), detached.getX());
            assertEquals(originalHealth, user.getHealth());
            detached.setX(-1000);
            detached.getWorld().setName("changed");
            assertEquals(original.getX(), user.getPosition().getX());
            assertEquals("world", user.getPosition().getWorld().getName());

            plugin.ownerContext = true;
            server.getScheduler().performOneTick();
            plugin.ownerContext = false;
            assertEquals(32, user.getPosition().getX());
            assertEquals(7, user.getHealth());
        } finally {
            plugin.ownerContext = true;
        }
    }

    public static class SnapshotPlugin extends BukkitHuskHomes {

        private boolean ownerContext = true;

        @Override
        public boolean isFolia() {
            return true;
        }

        @Override
        public boolean isOnPlayerThread(@NotNull Player player) {
            return ownerContext;
        }

        @Nullable
        @Override
        public Location getRespawnLocation(@NotNull Player player) {
            return null;
        }
    }
}
