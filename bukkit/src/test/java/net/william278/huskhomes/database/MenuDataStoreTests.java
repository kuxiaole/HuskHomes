/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.database;

import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.config.Settings;
import net.william278.huskhomes.position.Home;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.PositionMeta;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.user.User;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MenuDataStoreTests {
    @TempDir Path directory;

    private HuskHomes plugin(Database.Type type) {
        final HuskHomes plugin = mock(HuskHomes.class);
        final Settings settings = mock(Settings.class);
        final Settings.DatabaseSettings database = mock(Settings.DatabaseSettings.class);
        when(plugin.getSettings()).thenReturn(settings);
        when(settings.getDatabase()).thenReturn(database);
        when(database.getType()).thenReturn(type);
        when(database.getTableName(any())).thenAnswer(call -> "test_" + ((Database.Table) call.getArgument(0)).getDefaultName());
        when(plugin.getConfigDirectory()).thenReturn(directory);
        when(plugin.getResource(anyString())).thenAnswer(call -> getClass().getClassLoader().getResourceAsStream(call.getArgument(0)));
        return plugin;
    }

    private Database open(HuskHomes plugin, Database.Type type) {
        final Database database = type == Database.Type.H2 ? new H2Database(plugin) : new SqLiteDatabase(plugin);
        database.initialize();
        assertTrue(database.isLoaded());
        database.getMenuDataStore().initialize();
        return database;
    }

    private Home home(Database database, User owner) {
        database.ensureUser(owner);
        final Home home = Home.from(Position.at(10, 65, 15, World.from("world"), "remote"),
                PositionMeta.create("base", "keep"), owner);
        database.saveHome(home);
        assertTrue(database.getHome(home.getUuid()).isPresent());
        return home;
    }

    @ParameterizedTest
    @EnumSource(value = Database.Type.class, names = {"SQLITE", "H2"})
    void lateMenuWorkCannotReopenClosedDatabase(Database.Type type) {
        final Database database = open(plugin(type), type);
        database.close();
        assertThrows(IllegalStateException.class, () -> database.getMenuDataStore().getServerAliases());
        assertThrows(IllegalStateException.class, () -> database.getMenuDataStore().setServerAlias("server", "late"));
    }

    @ParameterizedTest
    @EnumSource(value = Database.Type.class, names = {"SQLITE", "H2"})
    void metadataPersistsAcrossIndependentConnectionsAndRestart(Database.Type type) {
        final HuskHomes plugin = plugin(type);
        final User owner = User.of(UUID.randomUUID(), "Owner");
        final Database first = open(plugin, type);
        final Home home = home(first, owner);
        try {
            first.getMenuDataStore().setServerAlias("Survival", "Living Land");
            assertTrue(first.getMenuDataStore().setHomeIcon(owner.getUuid(), home.getUuid(), "encoded-icon"));
            final Database second = open(plugin, type);
            try {
                assertEquals("Living Land", second.getMenuDataStore().getServerAliases().get("survival"));
                assertEquals("encoded-icon", second.getMenuDataStore().getHomeIcons(owner.getUuid()).get(home.getUuid()));
                second.getMenuDataStore().setServerAlias("SURVIVAL", "New Name");
                assertEquals("New Name", first.getMenuDataStore().getServerAliases().get("survival"));
                assertTrue(second.getMenuDataStore().setHomeIcon(owner.getUuid(), home.getUuid(), "replacement"));
                assertEquals("replacement", first.getMenuDataStore().getHomeIcons(owner.getUuid()).get(home.getUuid()));
            } finally { second.close(); }
        } finally { first.close(); }
        final Database restarted = open(plugin, type);
        try {
            assertEquals("replacement", restarted.getMenuDataStore().getHomeIcons(owner.getUuid()).get(home.getUuid()));
            restarted.getMenuDataStore().setServerAlias("Survival", "");
            assertTrue(restarted.getMenuDataStore().getServerAliases().isEmpty());
        } finally { restarted.close(); }
    }

    @ParameterizedTest
    @EnumSource(value = Database.Type.class, names = {"SQLITE", "H2"})
    void ownershipIsEnforcedAndDeletingHomesCascadesIconRows(Database.Type type) throws Exception {
        final Database database = open(plugin(type), type);
        final User owner = User.of(UUID.randomUUID(), "Owner");
        try {
            final Home home = home(database, owner);
            final var data = database.getMenuDataStore();
            assertFalse(data.setHomeIcon(UUID.randomUUID(), home.getUuid(), "forbidden"));
            assertTrue(data.setHomeIcon(owner.getUuid(), home.getUuid(), "keep"));
            assertFalse(data.setHomeIcon(UUID.randomUUID(), home.getUuid(), null));
            assertEquals("keep", data.getHomeIcons(owner.getUuid()).get(home.getUuid()));
            assertTrue(data.getHomeIcons(owner.getUuid(), java.util.List.of()).isEmpty());
            assertTrue(data.getHomeIcons(owner.getUuid(), java.util.List.of(UUID.randomUUID())).isEmpty());
            assertEquals("keep", data.getHomeIcons(owner.getUuid(), java.util.List.of(home.getUuid())).get(home.getUuid()));
            assertTrue(data.getHomeIcons(UUID.randomUUID()).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> data.setHomeIcon(owner.getUuid(), home.getUuid(), "x".repeat(48_001)));
            assertThrows(IllegalArgumentException.class, () -> data.setServerAlias("server", "x".repeat(129)));
            database.deleteHome(home.getUuid());
            assertFalse(data.setHomeIcon(owner.getUuid(), home.getUuid(), "deleted"));
            assertTrue(data.getHomeIcons(owner.getUuid()).isEmpty());
            final long rows = database.withMenuConnection(connection -> {
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery("SELECT COUNT(*) FROM test_huskhomes_saved_positions_menu_icons")) {
                    assertTrue(result.next());
                    return result.getLong(1);
                }
            });
            assertEquals(0, rows);
        } finally { database.close(); }
    }

    @ParameterizedTest
    @EnumSource(value = Database.Type.class, names = {"SQLITE", "H2"})
    void concurrentIconUpdatesDoNotLoseOtherHomeFields(Database.Type type) throws Exception {
        final Database database = open(plugin(type), type);
        final User owner = User.of(UUID.randomUUID(), "Owner");
        try (var executor = Executors.newFixedThreadPool(4)) {
            final Home home = home(database, owner);
            final var writes = IntStream.range(0, 16).mapToObj(index -> CompletableFuture.runAsync(() ->
                    assertTrue(database.getMenuDataStore().setHomeIcon(owner.getUuid(), home.getUuid(), "icon-" + index)), executor)).toList();
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            final Home unchanged = database.getHome(home.getUuid()).orElseThrow();
            assertEquals("base", unchanged.getMeta().getName());
            assertEquals("keep", unchanged.getMeta().getDescription());
            assertEquals(10, unchanged.getX());
            assertFalse(unchanged.isPublic());
            assertEquals(1, database.getMenuDataStore().getHomeIcons(owner.getUuid()).size());
            assertTrue(database.getMenuDataStore().setHomeIcon(owner.getUuid(), home.getUuid(), null));
            assertTrue(database.getMenuDataStore().getHomeIcons(owner.getUuid()).isEmpty());
        } finally { database.close(); }
    }
}
