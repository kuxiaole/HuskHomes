/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.database.Database;
import net.william278.huskhomes.hook.BukkitMenuHook;
import net.william278.huskhomes.position.*;
import net.william278.huskhomes.user.User;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MenuTests {
    private ServerMock server;
    private BukkitHuskHomes plugin;
    private PlayerMock player;
    private BukkitMenuManager menus;
    private MenuConfiguration config;

    @BeforeEach
    void setup() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        plugin = MockBukkit.load(BukkitHuskHomes.class);
        plugin.closeRandomTeleportEngine();
        assertNotNull(plugin.getHook(BukkitMenuHook.class).orElseThrow().manager());
        player = server.addPlayer("MenuPlayer");
        player.setOp(true);
        settle();
        plugin.getHook(BukkitMenuHook.class).orElseThrow().manager().close();
        config = MenuConfiguration.load(plugin);
        config.homes().set("input.timeout-seconds", 1);
        menus = new BukkitMenuManager(plugin, config);
        menus.register();
    }

    @AfterEach
    void teardown() {
        if (menus != null) menus.close();
        MockBukkit.unmock();
    }

    @Test
    void originalAliasesAndPermissionsRemainAvailable() {
        for (String alias : List.of("tpamenu", "xiaolehuskhomesmenu", "xiaoletpamenu", "tpmenu", "tpagui",
                "warpmenu", "warpui", "warpgui", "cyuhomes", "chomes", "cyuhuskhomes", "homemenu", "homesmenu")) {
            assertNotNull(server.getCommandMap().getCommand(alias), alias);
        }
        player.setOp(false);
        assertTrue(player.hasPermission("tpamenu.open"));
        assertTrue(player.hasPermission("tpamenu.warp.open"));
        assertTrue(player.hasPermission("cyuhuskhomes.use"));
        assertFalse(player.hasPermission("cyuhuskhomes.admin"));
        assertEquals("玩家传送", server.getCommandMap().getCommand("tpamenu").getDescription());
        assertEquals("地标传送", server.getCommandMap().getCommand("warpmenu").getDescription());
        assertEquals("我的家园", server.getCommandMap().getCommand("cyuhomes").getDescription());
    }

    @Test
    void homesDisplayRemoteCoordinatesAndOpenDetails() throws Exception {
        final Home home = home("remote", "survival");
        open("HOMES");
        assertEquals(1, view().entries.size());
        assertEquals("survival", view().entries.get(0).server());
        assertEquals(home.getUuid(), view().buttons.get(10).entry().id());
        click(10, ClickType.RIGHT);
        assertEquals(MenuView.Kind.DETAIL, view().kind);
        assertEquals("remote", view().home.name());
        click(31, ClickType.LEFT);
        assertEquals(MenuView.Kind.HOMES, view().kind);
    }

    @Test
    void paginationClampsAfterDataShrinks() throws Exception {
        for (int i = 0; i < 30; i++) home("home" + String.format("%02d", i), "server");
        open("HOMES");
        assertEquals(2, view().pages);
        click(53, ClickType.LEFT);
        assertEquals(1, view().page);
        assertEquals("home28", view().buttons.get(10).entry().name());
        assertEquals(0, MenuView.page(99, 0, 28));
        assertEquals(0, MenuView.page(-1, 50, 28));
        assertEquals(1, MenuView.page(99, 29, 28));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHIFT_LEFT", "SHIFT_RIGHT", "NUMBER_KEY", "SWAP_OFFHAND", "DOUBLE_CLICK", "DROP", "CONTROL_DROP"})
    void inventoryTransferClicksNeverExecuteOrMoveMenuItems(String type) throws Exception {
        home("keep", "server");
        open("HOMES");
        final var before = view();
        final var event = new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                10, ClickType.valueOf(type), InventoryAction.NOTHING, 0);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
        settle();
        assertSame(before, view());
        assertTrue(player.getInventory().isEmpty());
    }

    @Test
    void dragAndOldMenusStayProtectedDuringReload() throws Exception {
        open("HOMES");
        final var inventory = player.getOpenInventory();
        final var drag = new InventoryDragEvent(inventory, new ItemStack(Material.STONE),
                new ItemStack(Material.STONE, 2), false, Map.of(10, new ItemStack(Material.STONE)));
        server.getPluginManager().callEvent(drag);
        assertTrue(drag.isCancelled());
        menus.close();
        final var click = new InventoryClickEvent(inventory, InventoryType.SlotType.CONTAINER, 49,
                ClickType.LEFT, InventoryAction.PICKUP_ALL);
        server.getPluginManager().callEvent(click);
        assertTrue(click.isCancelled());
        settle();
        assertTrue(player.getOpenInventory().getTopInventory() == null
                || !(player.getOpenInventory().getTopInventory().getHolder() instanceof MenuView));
    }

    @Test
    void scheduledReloadCleanupDoesNotCloseAnotherInventory() throws Exception {
        open("HOMES");
        menus.close();
        final var other = Bukkit.createInventory(null, 9, "Other inventory");
        player.openInventory(other);
        settle();
        assertSame(other, player.getOpenInventory().getTopInventory());
    }

    @Test
    void queuedClickCannotActAfterPlayerSwitchesInventory() throws Exception {
        home("keep", "server");
        open("HOMES");
        final var event = new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                10, ClickType.RIGHT, InventoryAction.PICKUP_ALL);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
        final var other = Bukkit.createInventory(null, 9, "Other inventory");
        player.openInventory(other);
        settle();
        assertSame(other, player.getOpenInventory().getTopInventory());
    }

    @Test
    void renameThroughChatUsesRealHuskHomesCommand() throws Exception {
        final Home home = home("old", "server");
        detail();
        click(12, ClickType.LEFT);
        final var chat = new AsyncPlayerChatEvent(true, player, "newname", Set.of(player));
        server.getScheduler().executeAsyncEvent(chat).get(5, TimeUnit.SECONDS);
        assertTrue(chat.isCancelled());
        settle();
        assertEquals("newname", plugin.getDatabase().getHome(home.getUuid()).orElseThrow().getMeta().getName());
        assertFalse(menus.acceptInput(player.getUniqueId(), "another"));
    }

    @ParameterizedTest
    @CsvSource({"11,description-home", "13,relocate-home", "14,make-public-home", "15,make-private-home"})
    void homeEditButtonsUseExistingOperations(int slot, String operation) throws Exception {
        final Home home = home("edit", "server");
        if (operation.equals("make-private-home")) { home.setPublic(true); plugin.getDatabase().saveHome(home); }
        detail();
        click(slot, ClickType.LEFT);
        if (operation.equals("description-home")) { assertTrue(menus.acceptInput(player.getUniqueId(), "Ocean base")); settle(); }
        final Home updated = plugin.getDatabase().getHome(home.getUuid()).orElseThrow();
        switch (operation) {
            case "description-home" -> assertEquals("Ocean base", updated.getMeta().getDescription());
            case "relocate-home" -> assertEquals(player.getLocation().getX(), updated.getX());
            case "make-public-home" -> assertTrue(updated.isPublic());
            case "make-private-home" -> assertFalse(updated.isPublic());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"erase", "wrong", "cancel"})
    void deleteRequiresMatchingName(String response) throws Exception {
        final Home home = home("erase", "server");
        detail();
        click(22, ClickType.LEFT);
        assertTrue(menus.acceptInput(player.getUniqueId(), response));
        settle();
        assertEquals(!response.equals("erase"), plugin.getDatabase().getHome(home.getUuid()).isPresent());
    }

    @Test
    void expiredAndClosedInputCannotModifyHomes() throws Exception {
        final Home home = home("stay", "server");
        detail();
        click(12, ClickType.LEFT);
        server.getScheduler().performTicks(21);
        assertFalse(menus.acceptInput(player.getUniqueId(), "late"));
        detail();
        click(12, ClickType.LEFT);
        menus.close();
        assertFalse(menus.acceptInput(player.getUniqueId(), "afterreload"));
        assertEquals("stay", plugin.getDatabase().getHome(home.getUuid()).orElseThrow().getMeta().getName());
    }

    @Test
    void coreEditPermissionsAreNotBypassed() throws Exception {
        final Home home = home("protected", "server");
        player.addAttachment(plugin, "huskhomes.command.edithome", false);
        detail();
        click(12, ClickType.LEFT);
        assertTrue(menus.acceptInput(player.getUniqueId(), "denied"));
        settle();
        assertEquals("protected", plugin.getDatabase().getHome(home.getUuid()).orElseThrow().getMeta().getName());
    }

    @Test
    void createHomeClickIsSingleUseAndChoosesFreeName() throws Exception {
        home("home2", "server");
        open("HOMES");
        final var inventory = player.getOpenInventory();
        for (int i = 0; i < 2; i++) server.getPluginManager().callEvent(new InventoryClickEvent(inventory,
                InventoryType.SlotType.CONTAINER, 49, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        settle();
        final var all = plugin.getDatabase().getHomes(plugin.getOnlineUser(player));
        assertEquals(2, all.size());
        assertTrue(all.stream().anyMatch(h -> h.getMeta().getName().equals("home3")));
    }

    @Test
    void crossServerPlayerSnapshotDeduplicatesAndPrefersLocalServer() throws Exception {
        final var field = plugin.getSettings().getCrossServer().getClass().getDeclaredField("enabled");
        field.setAccessible(true);
        field.set(plugin.getSettings().getCrossServer(), true);
        final User remote = User.of(UUID.randomUUID(), "Remote");
        plugin.getGlobalUserList().put("survival", List.of(remote, User.of(player.getUniqueId(), player.getName())));
        assertEquals(List.of(remote.getUuid()), menus.players(player.getUniqueId()).stream().map(MenuEntry::id).toList());
        assertEquals("survival", menus.players(player.getUniqueId()).get(0).server());
        config.teleports().set("menu.show-self", true);
        assertEquals(plugin.getServerName(), menus.players(player.getUniqueId()).stream().filter(e -> e.id().equals(player.getUniqueId())).findFirst().orElseThrow().server());
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            assertEquals(Material.PLAYER_HEAD, view().inventory.getItem(10).getType());
        }
    }

    @Test
    void defaultsFollowCyuLayoutsAndKeepAddedControls() throws Exception {
        final var source = MenuConfiguration.Layout.read(fixture("cyu-homes"), true);
        final var detail = MenuConfiguration.Layout.read(fixture("cyu-home-detail"), false);
        assertEquals(source.size(), config.homeList().size());
        assertEquals(source.slots(), config.homeList().slots());
        for (int slot : List.of(0, 45, 53)) assertEquals(source.fixed().get(slot), config.homeList().fixed().get(slot));
        assertEquals(source.fixed().get(49).material(), config.homeList().fixed().get(49).material());
        assertEquals(source.fixed().get(49).actions(), config.homeList().fixed().get(49).actions());
        assertEquals(source.homeItem().material(), config.homeList().homeItem().material());
        assertEquals(detail.size(), config.homeDetail().size());
        for (int slot : List.of(0, 10, 11, 12, 13, 14, 15, 22, 31)) {
            assertEquals(detail.fixed().get(slot), config.homeDetail().fixed().get(slot));
        }
        assertEquals(Material.GLOW_ITEM_FRAME, config.homeDetail().fixed().get(16).material());
        assertEquals(Material.SPYGLASS, config.homeList().fixed().get(46).material());
        assertEquals(Material.HOPPER, config.homeList().fixed().get(47).material());
        assertEquals(Material.BRUSH, config.homeList().fixed().get(51).material());
        for (boolean warp : List.of(false, true)) {
            assertEquals(source.slots(), config.listContentSlots(warp));
            assertEquals(source.fixed().get(0).material(), config.listItem(warp, "filler").material());
            assertEquals(source.fixed().get(45).material(), config.listItem(warp, "previous").material());
            assertEquals(detail.fixed().get(31).material(), config.listItem(warp, "close").material());
        }
        assertEquals(source.slots(), config.serverContentSlots());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void tpaKeepsXiaoleCommandMessagesAndCloseSwitch(boolean close) throws Exception {
        final List<String> calls = captureCommands();
        config.teleports().set("menu.tpa-command", "/menucapture {player}");
        config.teleports().set("menu.close-after-request", close);
        config.teleports().set("menu.show-self", true);
        config.teleports().set("messages.prefix", "[menu] ");
        config.teleports().set("messages.opening", "opening");
        config.teleports().set("messages.request-sent", "sent {player}");
        drainMessages();
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            assertTrue(drainMessages().contains("[menu] opening"));
            final var before = view();
            click(10, ClickType.LEFT);
            assertEquals(List.of(player.getName()), calls);
            assertTrue(drainMessages().contains("[menu] sent " + player.getName()));
            assertEquals(!close, player.getOpenInventory().getTopInventory() == before.inventory);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void warpKeepsSafeIdentifierNamePlaceholderAndCloseSwitch(boolean close) throws Exception {
        final List<String> calls = captureCommands();
        final var warp = Warp.from(Position.at(5, 70, 5, World.from("world"), "remote"),
                PositionMeta.create("<red>Spawn", ""));
        plugin.getDatabase().saveWarp(warp);
        config.teleports().set("warp-menu.warp-command", "menucapture {warp} {name}");
        config.teleports().set("warp-menu.close-after-teleport", close);
        config.teleports().set("warp-menu.no-description", "No description configured");
        open("WARPS");
        assertTrue(view().inventory.getItem(10).getItemMeta().getLore().stream()
                .anyMatch(line -> line.contains("No description configured")));
        final var before = view();
        click(10, ClickType.LEFT);
        assertEquals(List.of(warp.getSafeIdentifier() + " " + warp.getName()), calls);
        assertEquals(!close, player.getOpenInventory().getTopInventory() == before.inventory);
    }

    @Test
    void xiaoleMessagesCanBeConfiguredOrSilenced() throws Exception {
        final var original = fixture("xiaole-original");
        original.getConfigurationSection("messages").getValues(false)
                .forEach((key, value) -> config.teleports().set("messages." + key, value));
        config.teleports().set("messages.prefix", "[xiaole] ");
        config.teleports().set("messages.only-player", "players only");
        config.teleports().set("messages.no-permission", "permission denied");
        config.teleports().set("messages.reloaded", "reload complete");
        config.teleports().set("messages.warp-command-failed", "warp command failed");
        config.teleports().set("messages.warp-opening", "");
        drainMessages();
        menus.commandMessage(player, "player-only", "TPA");
        menus.commandMessage(player, "no-permission", "WARPS");
        menus.commandMessage(player, "reload-success", "TPA");
        assertEquals(List.of("[xiaole] players only", "[xiaole] permission denied", "[xiaole] reload complete"), drainMessages());
        plugin.getDatabase().saveWarp(Warp.from(Position.at(5, 70, 5, World.from("world"), "remote"), PositionMeta.create("spawn", "")));
        config.teleports().set("warp-menu.warp-command", "missingmenuteleport {warp}");
        open("WARPS");
        assertTrue(drainMessages().isEmpty());
        click(10, ClickType.LEFT);
        assertTrue(drainMessages().contains("[xiaole] warp command failed"));
    }

    @Test
    void refreshCorrectsWarpPageAfterDeletionAndCloseWorks() throws Exception {
        final List<Warp> warps = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            final var warp = Warp.from(Position.at(5, 70, 5, World.from("world"), "remote"),
                    PositionMeta.create("warp" + String.format("%02d", i), ""));
            plugin.getDatabase().saveWarp(warp);
            warps.add(warp);
        }
        open("WARPS");
        click(53, ClickType.LEFT);
        for (int i = 1; i < warps.size(); i++) plugin.getDatabase().deleteWarp(warps.get(i).getUuid());
        click(48, ClickType.LEFT);
        assertEquals(0, view().page);
        assertEquals(1, view().entries.size());
        assertFalse(view().buttons.containsKey(53));
        final var before = view();
        click(50, ClickType.LEFT);
        assertNotSame(before.inventory, player.getOpenInventory().getTopInventory());
    }

    @Test
    void remoteTpaPaginationRefreshAndOfflineCheckUseGlobalSnapshot() throws Exception {
        final var enabled = plugin.getSettings().getCrossServer().getClass().getDeclaredField("enabled");
        enabled.setAccessible(true);
        enabled.set(plugin.getSettings().getCrossServer(), true);
        final List<User> remote = new ArrayList<>();
        for (int i = 0; i < 30; i++) remote.add(User.of(UUID.randomUUID(), "Remote" + String.format("%02d", i)));
        plugin.getGlobalUserList().put("survival", List.copyOf(remote));
        final List<String> calls = captureCommands();
        config.teleports().set("menu.tpa-command", "menucapture {player}");
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            assertEquals(2, view().pages);
            click(53, ClickType.LEFT);
            assertEquals("Remote28", view().buttons.get(10).entry().name());
            plugin.getGlobalUserList().put("survival", List.of(remote.get(0)));
            click(48, ClickType.LEFT);
            assertEquals(0, view().page);
            assertEquals(1, view().entries.size());
            plugin.getGlobalUserList().clear();
            click(10, ClickType.LEFT);
            assertTrue(calls.isEmpty());
        }
    }

    @Test
    void warpLoadFailureUsesXiaoleMessageAndClosesLoadingView() throws Exception {
        final Database original = plugin.getDatabase();
        final Database failed = mock(Database.class);
        when(failed.getWarps()).thenThrow(new IllegalStateException("Test unavailable database"));
        config.teleports().set("messages.prefix", "");
        config.teleports().set("messages.warp-load-failed", "warps unavailable");
        plugin.setDatabase(failed);
        try {
            drainMessages();
            menus.open(player, "WARPS");
            settle();
            assertTrue(drainMessages().contains("warps unavailable"));
            final var top = player.getOpenInventory().getTopInventory();
            assertTrue(top == null || !(top.getHolder() instanceof MenuView));
        } finally { plugin.setDatabase(original); }
    }

    @ParameterizedTest
    @CsvSource({"1,18", "19,27", "54,54", "99,54"})
    void xiaoleMenuSizesRoundUpAndReserveFooter(int requested, int expected) {
        for (String prefix : List.of("menu", "warp-menu")) {
            config.teleports().set(prefix + ".size", requested);
            config.teleports().set(prefix + ".content-border", false);
        }
        config.teleports().set("menu.player-slots", 99);
        config.teleports().set("warp-menu.warp-slots", 99);
        for (boolean warp : List.of(false, true)) {
            assertEquals(expected, config.listSize(warp));
            assertEquals(expected - 9, config.listSlots(warp));
        }
    }

    @Test
    void warpOverridesAndPlaceholdersPreserveSourceFeatures() throws Exception {
        config.teleports().set("warp-menu.warps.spawn.material", "GRASS_BLOCK");
        config.teleports().set("warp-menu.warps.spawn.name", "Spawn {warp}");
        final var warp = Warp.from(Position.at(5, 70, 5, World.from("world"), "survival"), PositionMeta.create("spawn", "Spawn point"));
        plugin.getDatabase().saveWarp(warp);
        open("WARPS");
        assertEquals(Material.GRASS_BLOCK, view().inventory.getItem(10).getType());
        assertEquals("Spawn spawn", view().inventory.getItem(10).getItemMeta().getDisplayName());
        assertEquals("survival", view().entries.get(0).server());
        final var own = home("alpha", "server");
        own.setPublic(true);
        assertEquals("1", MenuHomeCache.format(List.of(MenuEntry.position(own)), "public_homes", config));
        assertEquals("alpha", MenuHomeCache.format(List.of(MenuEntry.position(own)), "first_home", config));
        assertEquals("{name}", BukkitMenuManager.replace("{value}", Map.of("value", "{name}", "name", "unsafe")));
    }

    @Test
    void invalidLayoutRejectedAndExistingFilesNotOverwritten() throws Exception {
        final var invalid = new YamlConfiguration();
        invalid.set("rows", 1);
        invalid.set("layout", List.of("#########", "*********"));
        assertThrows(IllegalArgumentException.class, () -> MenuConfiguration.Layout.read(invalid, true));
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes-settings.yml");
        final String before = Files.readString(file);
        MenuConfiguration.load(plugin);
        assertEquals(before, Files.readString(file));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void styleUpgradeBacksUpDefaultsAndKeepsCustomSettings(int version) throws Exception {
        final YamlConfiguration baseline;
        try (var input = plugin.getResource("menus/style-v" + version + ".yml")) {
            baseline = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(input, StandardCharsets.UTF_8));
        }
        final Map<java.nio.file.Path, String> originals = new HashMap<>();
        for (String name : List.of("homes", "home-detail", "teleports", "messages")) {
            final var old = new YamlConfiguration();
            baseline.getConfigurationSection(name).getValues(true).forEach((key, value) -> {
                if (!(value instanceof org.bukkit.configuration.ConfigurationSection)) old.set(key, value);
            });
            if (name.equals("homes")) {
                old.set("items.Q.name", "Find my homes");
                old.setComments("items.Q.name", List.of("Keep this label"));
            } else {
                old.set("menu.tpa-command", "custom:tpa {player}");
                old.set("warp-menu.warps.spawn.material", "DIAMOND_BLOCK");
            }
            final var file = plugin.getDataFolder().toPath().resolve("menus/" + name + ".yml");
            old.save(file.toFile());
            originals.put(file, Files.readString(file));
        }
        final var settingsFile = plugin.getDataFolder().toPath().resolve("menus/homes-settings.yml");
        final String settingsBefore = Files.readString(settingsFile);
        final var upgraded = MenuConfiguration.load(plugin);
        assertEquals(Material.SPYGLASS, upgraded.homeList().fixed().get(46).material());
        assertEquals("Find my homes", upgraded.homeList().fixed().get(46).name());
        assertEquals(Material.HOPPER, upgraded.homeList().fixed().get(47).material());
        assertEquals(Material.LIGHT_BLUE_STAINED_GLASS_PANE, upgraded.listItem(false, "filler").material());
        assertEquals(Material.LIGHT_BLUE_BED, upgraded.homeList().homeItem().material());
        assertEquals(Material.RED_DYE, upgraded.homeDetail().fixed().get(22).material());
        assertEquals(4, upgraded.teleports().getInt("style-version"));
        assertEquals("&8玩家传送 ({page}/{pages})", upgraded.teleports().getString("menu.title"));
        assertEquals("&8地标传送 ({page}/{pages})", upgraded.teleports().getString("warp-menu.title"));
        assertEquals("&8我的家园 ({page}/{total})", upgraded.homeList().title());
        assertEquals("&8家园设置 | {home_name}", upgraded.homeDetail().title());
        assertEquals("&8选择服务器 ({page}/{pages})", upgraded.messages().getString("servers-title"));
        assertEquals("&8[&b传送&8] &r", upgraded.messages().getString("prefix"));
        assertEquals("&8[&b传送&8] &r", upgraded.teleports().getString("messages.prefix"));
        assertEquals(Material.SPYGLASS, upgraded.listItem(false, "search").material());
        assertEquals(Material.BRUSH, upgraded.listItem(false, "clear-search").material());
        assertEquals("custom:tpa {player}", upgraded.teleports().getString("menu.tpa-command"));
        assertEquals(Material.DIAMOND_BLOCK, upgraded.warpItem("spawn").material());
        assertEquals(28, upgraded.listSlots(false));
        assertEquals(settingsBefore, Files.readString(settingsFile));
        for (var original : originals.entrySet()) {
            final var file = original.getKey();
            assertEquals(original.getValue(), Files.readString(file.resolveSibling(file.getFileName() + ".style-v" + version + ".bak")));
            final String saved = Files.readString(file);
            MenuConfiguration.load(plugin);
            assertEquals(saved, Files.readString(file));
        }
        final var saved = YamlConfiguration.loadConfiguration(plugin.getDataFolder().toPath().resolve("menus/homes.yml").toFile());
        assertEquals(List.of("Keep this label"), saved.getComments("items.Q.name"));
    }

    @Test
    void partialOrInvalidItemOverridesKeepSemanticDefaultIcons() throws Exception {
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes.yml");
        final var partial = YamlConfiguration.loadConfiguration(file.toFile());
        partial.set("items.Q.material", "NOT_A_MATERIAL");
        partial.set("items.Q.name", "Search label");
        partial.set("items.F.material", null);
        partial.save(file.toFile());
        final var upgraded = MenuConfiguration.load(plugin);
        assertEquals(Material.SPYGLASS, upgraded.homeList().fixed().get(46).material());
        assertEquals("Search label", upgraded.homeList().fixed().get(46).name());
        assertEquals(Material.HOPPER, upgraded.homeList().fixed().get(47).material());
        assertEquals(Material.COMPASS, upgraded.listItem(false, "info").material());
    }

    @ParameterizedTest
    @CsvSource({"18, 9", "27, 7", "54, 28"})
    void framedAndCompactListsKeepContentOutOfNavigation(int size, int expected) {
        config.teleports().set("menu.size", size);
        config.teleports().set("menu.player-slots", 99);
        config.teleports().set("server-menu.size", size);
        config.teleports().set("server-menu.slots", 99);
        assertEquals(expected, config.listSlots(false));
        assertEquals(config.listContentSlots(false), config.serverContentSlots());
        assertTrue(config.listContentSlots(false).stream().allMatch(slot -> slot < size - 9));
        if (size >= 27) assertTrue(config.listContentSlots(false).stream()
                .allMatch(slot -> slot >= 9 && slot % 9 > 0 && slot % 9 < 8));
        config.teleports().set("menu.content-border", false);
        assertEquals(size - 9, config.listSlots(false));
    }

    @Test
    void framedWarpListPagesWithoutLosingOrOverlappingEntries() throws Exception {
        for (int i = 0; i < 30; i++) plugin.getDatabase().saveWarp(Warp.from(
                Position.at(5, 70, 5, World.from("world"), "server"),
                PositionMeta.create("warp" + String.format("%02d", i), "")));
        open("WARPS");
        assertEquals(2, view().pages);
        assertEquals(28, view().buttons.values().stream().filter(button -> button.entry() != null).count());
        click(53, ClickType.LEFT);
        assertEquals("warp28", view().buttons.get(10).entry().name());
        assertEquals(2, view().buttons.values().stream().filter(button -> button.entry() != null).count());
        assertFalse(view().buttons.containsKey(53));
        click(45, ClickType.LEFT);
        assertEquals("warp00", view().buttons.get(10).entry().name());
    }

    @Test
    void oldHomeSettingsGainVisibleAliasWithoutReplacingCustomValues() throws Exception {
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes-settings.yml");
        final var old = YamlConfiguration.loadConfiguration(file.toFile());
        old.set("server-alias", null);
        old.set("new-home.name-prefix", "base");
        old.setComments("new-home.name-prefix", List.of("Keep this custom prefix"));
        old.set("commands.set-home", "huskhomes:sethome {name}");
        old.set("input.timeout-seconds", 45);
        old.save(file.toFile());

        assertEquals("", MenuConfiguration.load(plugin).serverAlias());
        final var upgraded = YamlConfiguration.loadConfiguration(file.toFile());
        assertTrue(upgraded.contains("server-alias", true));
        assertEquals("", upgraded.getString("server-alias"));
        assertFalse(upgraded.getComments("server-alias").isEmpty());
        assertEquals("base", upgraded.getString("new-home.name-prefix"));
        assertEquals(List.of("Keep this custom prefix"), upgraded.getComments("new-home.name-prefix"));
        assertEquals("huskhomes:sethome {name}", upgraded.getString("commands.set-home"));
        assertEquals(45, upgraded.getInt("input.timeout-seconds"));

        upgraded.set("server-alias", "Custom Land");
        upgraded.save(file.toFile());
        final String before = Files.readString(file);
        assertEquals("Custom Land", MenuConfiguration.load(plugin).serverAlias());
        assertEquals(before, Files.readString(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"close", "quit", "reload"})
    void lateDatabaseCompletionCannotReopenDiscardedMenu(String action) throws Exception {
        final Home saved = home("slow", "server");
        final Database database = plugin.getDatabase();
        final Database slow = mock(Database.class);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        when(slow.getHomes(any())).thenAnswer(call -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return List.of(saved);
        });
        plugin.setDatabase(slow);
        try {
            menus.open(player, "HOMES");
            server.getScheduler().performTicks(2);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            switch (action) {
                case "close" -> player.closeInventory();
                case "quit" -> menus.onQuit(new PlayerQuitEvent(player, ""));
                case "reload" -> menus.close();
            }
            release.countDown();
            settle();
            final var top = player.getOpenInventory().getTopInventory();
            assertTrue(top == null || !(top.getHolder() instanceof MenuView view) || view.buttons.isEmpty());
        } finally {
            release.countDown();
            plugin.setDatabase(database);
        }
    }

    @Test
    void renamedHomeCannotBeDeletedUsingStaleConfirmation() throws Exception {
        final Home saved = home("original", "server");
        detail();
        click(22, ClickType.LEFT);
        saved.getMeta().setName("changed");
        plugin.getDatabase().saveHome(saved);
        assertTrue(menus.acceptInput(player.getUniqueId(), "original"));
        settle();
        assertTrue(plugin.getDatabase().getHome(saved.getUuid()).isPresent());
    }

    @Test
    void menuPermissionIsRecheckedAfterChatInput() throws Exception {
        final Home saved = home("stay", "server");
        detail();
        click(12, ClickType.LEFT);
        player.addAttachment(plugin, "cyuhuskhomes.use", false);
        assertTrue(menus.acceptInput(player.getUniqueId(), "notallowed"));
        settle();
        assertEquals("stay", plugin.getDatabase().getHome(saved.getUuid()).orElseThrow().getMeta().getName());
    }

    @Test
    void menuReloadReplacesManagerAndRetiresInputs() throws Exception {
        home("keep", "server");
        detail();
        click(12, ClickType.LEFT);
        menus.close();
        final var result = new AtomicReference<Boolean>();
        final var hook = plugin.getHook(BukkitMenuHook.class).orElseThrow();
        hook.reload(result::set);
        settle();
        assertEquals(Boolean.TRUE, result.get());
        assertFalse(menus.acceptInput(player.getUniqueId(), "stale"));
        menus = hook.manager();
        open("HOMES");
        assertEquals("keep", view().entries.get(0).name());
    }

    @Test
    void skinTextureParserRejectsInvalidOrUntrustedUrls() {
        final String valid = "{\"textures\":{\"SKIN\":{\"url\":\"https://textures.minecraft.net/texture/test\",\"metadata\":{\"model\":\"slim\"}}}}";
        final String encoded = Base64.getEncoder().encodeToString(valid.getBytes(StandardCharsets.UTF_8));
        assertTrue(MenuSkins.Texture.decode(encoded).orElseThrow().slim());
        assertTrue(MenuSkins.Texture.decode("invalid").isEmpty());
        assertTrue(MenuSkins.Texture.decode(Base64.getEncoder().encodeToString(valid.replace("textures.minecraft.net", "example.com")
                .getBytes(StandardCharsets.UTF_8))).isEmpty());
    }

    @Test
    void searchIsCaseInsensitiveAndSurvivesPagingDetailsAndBack() throws Exception {
        for (int i = 0; i < 30; i++) home("Ocean" + String.format("%02d", i), "remote");
        home("Mountain", "remote");
        open("HOMES");
        search("oCeAn");
        assertEquals(30, view().entries.size());
        click(53, ClickType.LEFT);
        assertEquals(1, view().page);
        assertEquals("Ocean28", view().buttons.get(10).entry().name());
        click(10, ClickType.RIGHT);
        click(31, ClickType.LEFT);
        assertEquals(1, view().page);
        assertEquals(30, view().entries.size());
        control("[search_homes]", ClickType.RIGHT);
        assertEquals(31, view().entries.size());
        assertEquals(0, view().page);
    }

    @Test
    void serverAliasesAreDisplayedButFiltersRetainRoutingIds() throws Exception {
        home("OceanA", "survival-internal");
        home("MountainA", "survival-internal");
        home("OceanB", "resource-internal");
        final var data = plugin.getDatabase().getMenuDataStore();
        data.setServerAlias("survival-internal", "Survival Land");
        data.setServerAlias("resource-internal", "Resources");
        open("HOMES");
        search("Ocean");
        control("[filter_server]", ClickType.LEFT);
        assertEquals(MenuView.Kind.SERVERS, view().kind);
        final int slot = view().buttons.entrySet().stream().filter(e -> e.getValue().entry() != null
                && e.getValue().entry().server().equals("survival-internal")).findFirst().orElseThrow().getKey();
        assertEquals("Survival Land", org.bukkit.ChatColor.stripColor(view().inventory.getItem(slot).getItemMeta().getDisplayName()));
        click(slot, ClickType.LEFT);
        assertEquals(List.of("OceanA"), view().entries.stream().map(MenuEntry::name).toList());
        final var lore = view().inventory.getItem(10).getItemMeta().getLore();
        assertTrue(lore.stream().anyMatch(line -> line.contains("Survival Land")));
        assertFalse(lore.stream().anyMatch(line -> line.contains("survival-internal")));
        assertEquals("survival-internal", view().entries.get(0).server());
        control("[filter_server]", ClickType.LEFT);
        final int selected = view().buttons.entrySet().stream().filter(e -> e.getValue().entry() != null
                && e.getValue().entry().server().equals("survival-internal")).findFirst().orElseThrow().getKey();
        assertEquals(Material.BEACON, view().inventory.getItem(selected).getType());
        assertEquals(Material.ENDER_EYE, view().inventory.getItem(48).getType());
        control("[back]", ClickType.LEFT);
        control("[filter_server]", ClickType.RIGHT);
        assertEquals(2, view().entries.size());
        control("[clear_filters]", ClickType.LEFT);
        assertEquals(3, view().entries.size());
    }

    @Test
    void unknownAndDuplicateAliasesRemainSeparateWithoutExposingIds() throws Exception {
        for (String name : List.of("hidden-one", "hidden-two", "hidden-three", "hidden-four")) home(name, name);
        final var data = plugin.getDatabase().getMenuDataStore();
        data.setServerAlias("hidden-one", "Same");
        data.setServerAlias("hidden-two", "Same");
        open("HOMES");
        control("[filter_server]", ClickType.LEFT);
        assertEquals(4, view().entries.size());
        assertEquals(4, view().entries.stream().map(MenuEntry::name).distinct().count());
        assertTrue(view().entries.stream().noneMatch(entry -> entry.name().contains("hidden-")));
    }

    @Test
    void searchWithNoMatchesCanBeClearedAndCancelRetainsPreviousQuery() throws Exception {
        home("Ocean", "server");
        home("Mountain", "server");
        open("HOMES");
        search("missing");
        assertTrue(view().entries.isEmpty());
        assertEquals(Material.GLASS_BOTTLE, view().inventory.getItem(22).getType());
        search("cancel");
        assertTrue(view().entries.isEmpty());
        control("[clear_filters]", ClickType.LEFT);
        assertEquals(2, view().entries.size());
    }

    @Test
    void searchRejectsOversizeAndStaleInputs() throws Exception {
        home("Ocean", "server");
        open("HOMES");
        search("x".repeat(65));
        assertEquals(1, view().entries.size());
        control("[search_homes]", ClickType.LEFT);
        server.getScheduler().performTicks(21);
        assertFalse(menus.acceptInput(player.getUniqueId(), "late"));
        open("HOMES");
        control("[search_homes]", ClickType.LEFT);
        menus.close();
        assertFalse(menus.acceptInput(player.getUniqueId(), "late"));
    }

    @Test
    void heldItemIconPreservesMetadataAndDoesNotConsumeItem() throws Exception {
        try (var nativeConversions = mockNativeItemConversions()) {
            final Home saved = home("Custom", "remote");
            final ItemStack held = new ItemStack(Material.DIAMOND_SWORD, 3);
            final var meta = held.getItemMeta();
            meta.setDisplayName("Original name");
            meta.setLore(List.of("Original lore"));
            meta.setCustomModelData(1234);
            meta.setUnbreakable(true);
            held.setItemMeta(meta);
            final var serialized = new YamlConfiguration();
            serialized.loadFromString(new String(Base64.getDecoder().decode(plugin.createMenuItemCodec().encode(held).substring(5)), StandardCharsets.UTF_8));
            assertNotNull(serialized.getItemStack("icon"));
            player.getInventory().setItemInMainHand(held);
            detail();
            control("[home_icon]", ClickType.LEFT);
            assertEquals(held, player.getInventory().getItemInMainHand());
            assertTrue(plugin.getDatabase().getMenuDataStore().getHomeIcons(player.getUniqueId()).containsKey(saved.getUuid()));
            click(31, ClickType.LEFT);
            final ItemStack icon = view().inventory.getItem(10);
            assertEquals(Material.DIAMOND_SWORD, icon.getType());
            assertEquals(1, icon.getAmount());
            assertEquals(1234, icon.getItemMeta().getCustomModelData());
            assertTrue(icon.getItemMeta().isUnbreakable());
            assertTrue(icon.getItemMeta().getDisplayName().contains("Custom"));
            assertEquals(held, player.getInventory().getItemInMainHand());
            click(10, ClickType.RIGHT);
            control("[home_icon]", ClickType.RIGHT);
            click(31, ClickType.LEFT);
            assertEquals(Material.LIGHT_BLUE_BED, view().inventory.getItem(10).getType());
            assertTrue(plugin.getDatabase().getMenuDataStore().getHomeIcons(player.getUniqueId()).isEmpty());
        }
    }

    @Test
    void emptyHandAndMissingEditPermissionCannotReplaceIcon() throws Exception {
        try (var nativeConversions = mockNativeItemConversions()) {
            final Home saved = home("Custom", "server");
            final String original = plugin.createMenuItemCodec().encode(new ItemStack(Material.EMERALD));
            plugin.getDatabase().getMenuDataStore().setHomeIcon(player.getUniqueId(), saved.getUuid(), original);
            detail();
            control("[home_icon]", ClickType.LEFT);
            assertEquals(original, plugin.getDatabase().getMenuDataStore().getHomeIcons(player.getUniqueId()).get(saved.getUuid()));
            player.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND));
            player.addAttachment(plugin, "huskhomes.command.edithome", false);
            control("[home_icon]", ClickType.LEFT);
            control("[home_icon]", ClickType.RIGHT);
            assertEquals(original, plugin.getDatabase().getMenuDataStore().getHomeIcons(player.getUniqueId()).get(saved.getUuid()));
        }
    }

    @Test
    void iconPersistsAcrossManagersAndCannotOverwriteHomeEdits() throws Exception {
        try (var nativeConversions = mockNativeItemConversions()) {
            final Home saved = home("Before", "remote");
            detail();
            saved.getMeta().setName("After");
            saved.getMeta().setDescription("New description");
            saved.setPublic(true);
            plugin.getDatabase().saveHome(saved);
            player.getInventory().setItemInMainHand(new ItemStack(Material.EMERALD));
            control("[home_icon]", ClickType.LEFT);
            assertEquals("After", view().home.name());
            assertTrue(view().home.publicHome());
            assertEquals("New description", view().home.description());
            menus.close();
            menus = new BukkitMenuManager(plugin, config);
            menus.register();
            open("HOMES");
            assertEquals(Material.EMERALD, view().inventory.getItem(10).getType());
        }
    }

    @Test
    void corruptOrUnsupportedIconsUseDefaultWithoutBreakingMenu() throws Exception {
        final Home saved = home("Corrupt", "server");
        plugin.getDatabase().getMenuDataStore().setHomeIcon(player.getUniqueId(), saved.getUuid(), "yaml:invalid");
        open("HOMES");
        assertEquals(Material.LIGHT_BLUE_BED, view().inventory.getItem(10).getType());
        assertNull(plugin.createMenuItemCodec().decode("unknown:data"));
        assertNull(plugin.createMenuItemCodec().decode("x".repeat(48_001)));
    }

    @Test
    void legacyLayoutsReceiveControlsWithoutOverwritingExistingActions() throws Exception {
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes.yml");
        final YamlConfiguration old = YamlConfiguration.loadConfiguration(file.toFile());
        old.set("layout", List.of("#########", "#*******#", "#*******#", "#*******#", "#*******#", "P###S###N"));
        for (String key : List.of("Q", "F", "C")) old.set("items." + key, null);
        // A pre-existing symbol with an unrelated meaning must not hide the new search action.
        old.set("items.Q.actions", List.of("[close]"));
        old.save(file.toFile());
        final String before = Files.readString(file);
        final var upgraded = MenuConfiguration.load(plugin).homeList();
        assertEquals(28, upgraded.slots().size());
        assertTrue(upgraded.fixed().get(49).actions().contains("[set_home]"));
        for (String action : List.of("[search_homes]", "[filter_server]", "[clear_filters]")) {
            assertEquals(1, upgraded.fixed().values().stream().filter(item -> item.actions().contains(action)).count());
        }
        assertEquals(before, Files.readString(file));
    }

    @Test
    void serverSelectorPagesAndBackPreserveHomePage() throws Exception {
        for (int i = 0; i < 46; i++) home("Home" + String.format("%02d", i), "server" + i);
        open("HOMES");
        click(53, ClickType.LEFT);
        assertEquals(1, view().page);
        control("[filter_server]", ClickType.LEFT);
        assertEquals(2, view().pages);
        click(53, ClickType.LEFT);
        assertEquals(1, view().page);
        assertNotNull(view().buttons.get(10).entry());
        control("[back]", ClickType.LEFT);
        assertEquals(MenuView.Kind.HOMES, view().kind);
        assertEquals(1, view().page);
    }

    @Test
    void searchSupportsChineseNamesAndIgnoresLegacyColorCodes() {
        final MenuEntry entry = new MenuEntry(UUID.randomUUID(), "&b\u6d77\u8fb9\u57fa\u5730", "", "world", "server", 0, 64, 0, false);
        assertEquals(List.of(entry), new HomeQuery("\u6d77\u8fb9", null).apply(List.of(entry)));
    }

    @Test
    void aliasesPublishOnReloadAndRetainRemoteOfflineAliases() throws Exception {
        final var data = plugin.getDatabase().getMenuDataStore();
        data.setServerAlias("offline-internal", "Offline Land");
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes-settings.yml");
        final var settings = YamlConfiguration.loadConfiguration(file.toFile());
        settings.set("server-alias", "Local Land");
        settings.save(file.toFile());
        final String routing = plugin.getServerName();
        final AtomicReference<Boolean> result = new AtomicReference<>();
        plugin.getHook(BukkitMenuHook.class).orElseThrow().reload(result::set);
        settle();
        assertEquals(Boolean.TRUE, result.get());
        assertEquals("Local Land", data.getServerAliases().get(routing.toLowerCase(Locale.ROOT)));
        assertEquals("Offline Land", data.getServerAliases().get("offline-internal"));
        assertEquals(routing, plugin.getServerName());
    }

    @Test
    void playerSearchMatchesNameFragmentsLocallyAndAcrossServers() throws Exception {
        server.addPlayer("OceanLocal");
        settle();
        remotePlayers("OceanRemote", "Mountain");
        final List<String> calls = captureCommands();
        config.teleports().set("menu.tpa-command", "menucapture {player}");
        config.teleports().set("menu.close-after-request", false);
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            assertEquals(Material.SPYGLASS, view().inventory.getItem(46).getType());
            assertEquals(Material.BRUSH, view().inventory.getItem(51).getType());
            playerSearch("  cEaN  ");
            assertEquals(List.of("OceanLocal", "OceanRemote"), view().entries.stream().map(MenuEntry::name).toList());
            assertTrue(view().inventory.getItem(46).getItemMeta().getLore().stream().anyMatch(line -> line.contains("cEaN")));
            assertEquals("survival", view().buttons.get(11).entry().server());
            click(11, ClickType.LEFT);
            assertEquals(List.of("OceanRemote"), calls);
            control("[search_players]", ClickType.RIGHT);
            assertEquals(3, view().entries.size());
            assertEquals(0, view().page);
        }
    }

    @Test
    void playerSearchSurvivesPagingRefreshCancelAndOversizeInput() throws Exception {
        final String[] names = new String[31];
        for (int i = 0; i < 30; i++) names[i] = "Remote" + String.format("%02d", i);
        names[30] = "Other";
        remotePlayers(names);
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            playerSearch("mOt");
            assertEquals(30, view().entries.size());
            click(53, ClickType.LEFT);
            assertEquals("Remote28", view().buttons.get(10).entry().name());
            click(48, ClickType.LEFT);
            assertEquals(1, view().page);
            playerSearch("cancel");
            assertEquals(1, view().page);
            assertEquals(30, view().entries.size());
            playerSearch("x".repeat(65));
            assertEquals(1, view().page);
            assertEquals(30, view().entries.size());
            remotePlayers("Remote00", "Other");
            click(48, ClickType.LEFT);
            assertEquals(0, view().page);
            assertEquals(List.of("Remote00"), view().entries.stream().map(MenuEntry::name).toList());
            control("[clear_player_search]", ClickType.LEFT);
            assertEquals(2, view().entries.size());
            playerSearch("Remote");
            open("TPA");
            assertEquals(2, view().entries.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", ".*", "Remote|Other"})
    void playerSearchTreatsInputLiterallyAndEmptyResultsRemainUsable(String search) throws Exception {
        remotePlayers("Remote", "Other");
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            playerSearch(search);
            assertTrue(view().entries.isEmpty());
            assertEquals(1, view().pages);
            assertEquals(Material.GRAY_DYE, view().inventory.getItem(22).getType());
            assertTrue(view().inventory.getItem(22).getItemMeta().getDisplayName().contains("没有匹配"));
            assertFalse(view().buttons.containsKey(22));
            playerSearch("cancel");
            assertTrue(view().entries.isEmpty());
            playerSearch("   ");
            assertEquals(2, view().entries.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"timeout", "quit", "reload", "reopen"})
    void retiredPlayerSearchInputsCannotReopenMenus(String cause) throws Exception {
        open("TPA");
        control("[search_players]", ClickType.LEFT);
        switch (cause) {
            case "timeout" -> server.getScheduler().performTicks(21);
            case "quit" -> menus.onQuit(new PlayerQuitEvent(player, ""));
            case "reload" -> menus.close();
            case "reopen" -> open("HOMES");
        }
        assertFalse(menus.acceptInput(player.getUniqueId(), "late"));
        settle();
        if (cause.equals("reopen")) assertEquals(MenuView.Kind.HOMES, view().kind);
        else assertNull(player.getOpenInventory().getTopInventory());
    }

    @Test
    void playerSearchUsesPrivateChatInputAndRechecksPermissions() throws Exception {
        remotePlayers("Remote");
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            control("[search_players]", ClickType.LEFT);
            final var chat = new AsyncPlayerChatEvent(true, player, "emo", Set.of(player));
            server.getScheduler().executeAsyncEvent(chat).get(5, TimeUnit.SECONDS);
            assertTrue(chat.isCancelled());
            settle();
            assertEquals(List.of("Remote"), view().entries.stream().map(MenuEntry::name).toList());
            control("[search_players]", ClickType.LEFT);
            player.addAttachment(plugin, "tpamenu.open", false);
            assertTrue(menus.acceptInput(player.getUniqueId(), "rem"));
            settle();
            assertNull(player.getOpenInventory().getTopInventory());
            assertFalse(menus.acceptInput(player.getUniqueId(), "again"));
        }
    }

    @Test
    void allMenuTitlesUsePlayerFacingNames() throws Exception {
        home("Base", "server");
        // This MockBukkit version discards chest titles; inspect the actual API argument.
        final AtomicReference<String> title = new AtomicReference<>();
        try (var bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS)) {
            bukkit.when(() -> Bukkit.createInventory(any(org.bukkit.inventory.InventoryHolder.class), anyInt(), anyString()))
                    .thenAnswer(call -> {
                        title.set(org.bukkit.ChatColor.stripColor(call.getArgument(2)));
                        return server.createInventory(call.getArgument(0), call.<Integer>getArgument(1), call.<String>getArgument(2));
                    });
            open("HOMES");
            assertEquals("我的家园 (1/1)", title.get());
            click(10, ClickType.RIGHT);
            assertEquals("家园设置 | Base", title.get());
            click(31, ClickType.LEFT);
            control("[filter_server]", ClickType.LEFT);
            assertEquals("选择服务器 (1/1)", title.get());
            open("TPA");
            assertEquals("玩家传送 (1/1)", title.get());
            open("WARPS");
            assertEquals("地标传送 (1/1)", title.get());
            assertEquals("&8加载中", config.messages().getString("menu-loading-title"));
        }
    }

    @Test
    void originalCyuTitlesMigrateButCustomTitlesRemain() throws Exception {
        for (String name : List.of("homes", "home-detail")) {
            fixture("cyu-" + name).save(plugin.getDataFolder().toPath().resolve("menus/" + name + ".yml").toFile());
        }
        final var messagesFile = plugin.getDataFolder().toPath().resolve("menus/messages.yml");
        final var messages = new YamlConfiguration();
        messages.set("prefix", "&f[&bcyuhomes&f] ");
        messages.save(messagesFile.toFile());
        final var upgraded = MenuConfiguration.load(plugin);
        assertEquals("&8我的家园 ({page}/{total})", upgraded.homeList().title());
        assertEquals("&8家园设置 | {home_name}", upgraded.homeDetail().title());
        assertEquals("&8[&b传送&8] &r", upgraded.messages().getString("prefix"));
        assertTrue(upgraded.homeList().fixed().get(49).lore().stream()
                .noneMatch(line -> line.contains("HuskHomes") || line.contains("cyuhuskhomes")));
        final var file = plugin.getDataFolder().toPath().resolve("menus/homes.yml");
        final var custom = YamlConfiguration.loadConfiguration(file.toFile());
        custom.set("style-version", 3);
        custom.set("title", "My custom homes");
        custom.save(file.toFile());
        messages.set("prefix", "[My server] ");
        messages.save(messagesFile.toFile());
        final var customized = MenuConfiguration.load(plugin);
        assertEquals("My custom homes", customized.homeList().title());
        assertEquals("[My server] ", customized.messages().getString("prefix"));
    }

    @ParameterizedTest
    @ValueSource(ints = {18, 27, 54})
    void playerSearchControlsStayInFooterAtEverySupportedSize(int size) throws Exception {
        config.teleports().set("menu.size", size);
        remotePlayers("Remote");
        try (var profiles = mockHeadProfiles()) {
            open("TPA");
            final int bottom = size - 9;
            assertEquals(List.of("[search_players]"), view().buttons.get(bottom + 1).actions());
            assertEquals(List.of("[clear_player_search]"), view().buttons.get(bottom + 6).actions());
            assertEquals(Material.SPYGLASS, view().inventory.getItem(bottom + 1).getType());
            assertEquals(Material.BRUSH, view().inventory.getItem(bottom + 6).getType());
            playerSearch("missing");
            assertTrue(view().entries.isEmpty());
            control("[clear_player_search]", ClickType.LEFT);
            assertEquals(List.of("Remote"), view().entries.stream().map(MenuEntry::name).toList());
        }
    }

    private void remotePlayers(String... names) throws Exception {
        final var enabled = plugin.getSettings().getCrossServer().getClass().getDeclaredField("enabled");
        enabled.setAccessible(true);
        enabled.set(plugin.getSettings().getCrossServer(), true);
        plugin.getGlobalUserList().put("survival", Arrays.stream(names).map(name -> User.of(UUID.randomUUID(), name)).toList());
    }

    private void playerSearch(String text) throws Exception {
        control("[search_players]", ClickType.LEFT);
        assertTrue(menus.acceptInput(player.getUniqueId(), text));
        settle();
    }

    private void search(String text) throws Exception {
        control("[search_homes]", ClickType.LEFT);
        assertTrue(menus.acceptInput(player.getUniqueId(), text));
        settle();
    }

    private YamlConfiguration fixture(String name) throws Exception {
        try (var input = getClass().getResourceAsStream("/menus/" + name + ".yml")) {
            assertNotNull(input);
            return YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(input, StandardCharsets.UTF_8));
        }
    }

    private List<String> captureCommands() {
        final List<String> calls = new ArrayList<>();
        server.getCommandMap().register("test", new org.bukkit.command.Command("menucapture") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
                calls.add(String.join(" ", args));
                return true;
            }
        });
        return calls;
    }

    private List<String> drainMessages() {
        final List<String> messages = new ArrayList<>();
        String next;
        while ((next = player.nextMessage()) != null) messages.add(next);
        return messages;
    }

    private AutoCloseable mockHeadProfiles() {
        // MockBukkit 1.20 does not implement native skull profile assignment.
        final ItemFactory factory = spy(Bukkit.getItemFactory());
        doAnswer(call -> {
            final SkullMeta meta = spy((SkullMeta) call.callRealMethod());
            doNothing().when(meta).setOwnerProfile(any());
            doReturn(meta).when(meta).clone();
            return meta;
        }).when(factory).getItemMeta(Material.PLAYER_HEAD);
        doAnswer(call -> call.getArgument(0)).when(factory).asMetaFor(any(org.bukkit.inventory.meta.ItemMeta.class), eq(Material.PLAYER_HEAD));
        final var bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
        bukkit.when(Bukkit::getItemFactory).thenReturn(factory);
        return bukkit;
    }

    private AutoCloseable mockNativeItemConversions() {
        // MockBukkit 1.20 lacks material data-fixing, ItemMeta versioning and CraftItemStack conversion.
        // Keep the real YAML codec, metadata serialization, SQL storage and rendering under test.
        final var unsafe = spy(Bukkit.getUnsafe());
        doAnswer(call -> Material.valueOf(call.getArgument(0))).when(unsafe).getMaterial(anyString(), anyInt());
        final var factory = spy(Bukkit.getItemFactory());
        doAnswer(call -> call.getArgument(0)).when(factory).ensureServerConversions(any());
        final var serverView = spy(server);
        doReturn(factory).when(serverView).getItemFactory();
        final var bukkit = mockStatic(Bukkit.class, CALLS_REAL_METHODS);
        bukkit.when(Bukkit::getServer).thenReturn(serverView);
        bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
        final var stacks = mockStatic(ItemStack.class, CALLS_REAL_METHODS);
        stacks.when(() -> ItemStack.deserialize(anyMap())).thenAnswer(call -> {
            final Map<String, Object> serialized = call.getArgument(0);
            if (serialized.get("meta") instanceof org.bukkit.inventory.meta.ItemMeta meta) {
                final var versioned = spy(meta);
                doNothing().when(versioned).setVersion(anyInt());
                serialized.put("meta", versioned);
            }
            return call.callRealMethod();
        });
        return () -> { stacks.close(); bukkit.close(); };
    }

    private void control(String action, ClickType click) throws Exception {
        final int slot = view().buttons.entrySet().stream().filter(entry -> entry.getValue().actions().contains(action))
                .findFirst().orElseThrow().getKey();
        click(slot, click);
    }

    private Home home(String name, String serverName) {
        final User user = User.of(player.getUniqueId(), player.getName());
        final Home home = Home.from(Position.at(23, 75, -4, World.from("world"), serverName), PositionMeta.create(name, "Description"), user);
        plugin.getDatabase().saveHome(home);
        return home;
    }

    private void detail() throws Exception { open("HOMES"); click(10, ClickType.RIGHT); }
    private MenuView view() { return assertInstanceOf(MenuView.class, player.getOpenInventory().getTopInventory().getHolder()); }
    private void open(String kind) throws Exception { menus.open(player, kind); settle(); assertEquals(MenuView.Kind.valueOf(kind), view().kind); }
    private void click(int slot, ClickType click) throws Exception {
        final var event = new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER, slot, click, InventoryAction.PICKUP_ALL);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
        settle();
    }
    private void settle() throws Exception {
        for (int i = 0; i < 8; i++) {
            server.getScheduler().performOneTick();
            // waitAsyncTasksFinished drains delayed sync tasks too, expiring chat input prematurely.
            Thread.sleep(10);
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!server.getScheduler().getActiveWorkers().isEmpty() && System.nanoTime() < deadline) Thread.sleep(2);
            assertTrue(server.getScheduler().getActiveWorkers().isEmpty(), "Async work should finish without advancing delayed input timers");
        }
    }
}
