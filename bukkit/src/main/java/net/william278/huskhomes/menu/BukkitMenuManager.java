/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import me.clip.placeholderapi.PlaceholderAPI;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.database.MenuDataStore;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.user.User;
import net.william278.huskhomes.util.Task;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Registry;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;

import static net.william278.huskhomes.menu.MenuView.Kind;

/** One cancellable session per viewer; live inventory/player access stays on its owner. */
public final class BukkitMenuManager implements Listener, AutoCloseable {
    private final BukkitHuskHomes plugin;
    private final MenuConfiguration config;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Input> inputs = new ConcurrentHashMap<>();
    private final MenuHomeCache homes;
    private final MenuSkins skins;
    private final Listener chat;
    private final MenuItemCodec icons;
    private final MenuSounds sounds = new MenuSounds(Registry.SOUNDS);
    private MenuPlaceholderExpansion expansion;
    private volatile boolean closed;

    public BukkitMenuManager(BukkitHuskHomes plugin, MenuConfiguration config) {
        this.plugin = plugin;
        this.config = config;
        homes = new MenuHomeCache(plugin, config);
        skins = plugin.isDependencyAvailable("SkinsRestorer") ? new MenuSkins(config, plugin.getServer().getOnlineMode()) : null;
        chat = plugin.createMenuChatListener(this);
        icons = plugin.createMenuItemCodec();
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(chat, plugin);
        if (plugin.isDependencyAvailable("PlaceholderAPI")) {
            expansion = new MenuPlaceholderExpansion(this, plugin.getPluginVersion().toStringWithoutMetadata());
            if (!expansion.register()) {
                expansion = null;
                plugin.log(Level.WARNING, "Could not register cyuhuskhomes placeholders; remove the standalone menu plugin");
            }
        }
    }

    public String placeholder(UUID user, String key) { return homes.value(user, key); }

    public void open(Player player, String menu) {
        final OnlineUser user = plugin.getOnlineUser(player);
        plugin.runSync(() -> {
            if (!closed && user.isValid()) start(player, user, Kind.valueOf(menu), 0, null);
        }, user);
    }

    private void start(Player player, OnlineUser user, Kind kind, int requestedPage, MenuEntry home) {
        start(player, user, kind, requestedPage, home, HomeQuery.ALL, 0, "");
    }

    private void navigate(Session session, Kind kind, int page, MenuEntry home) {
        start(session.player, session.user, kind, page, home, session.query, session.homePage, session.playerSearch);
    }

    private void query(Session session, HomeQuery query) {
        start(session.player, session.user, Kind.HOMES, 0, null, query, 0, "");
    }

    private void searchPlayers(Session session, String search) {
        start(session.player, session.user, Kind.TPA, 0, null, HomeQuery.ALL, 0, search);
    }

    private void start(Player player, OnlineUser user, Kind kind, int requestedPage, MenuEntry home,
                       HomeQuery query, int homePage, String playerSearch) {
        if (closed || !player.hasPermission(permission(kind))) {
            commandMessage(player, "no-permission", kind.name());
            return;
        }
        forget(player.getUniqueId());
        final Session session = new Session(player, user, kind, query, homePage, playerSearch);
        sessions.put(user.getUuid(), session);
        if (kind == Kind.TPA || kind == Kind.WARPS) {
            teleportMessage(player, kind == Kind.TPA ? "opening" : "warp-opening", Map.of());
        }
        final MenuView loading = new MenuView(this, user.getUuid(), kind, 0, 1, List.of(), home, Map.of());
        final int size = switch (kind) {
            case HOMES -> config.homeList().size();
            case DETAIL -> config.homeDetail().size();
            case SERVERS -> config.serverSize();
            default -> config.listSize(kind == Kind.WARPS);
        };
        loading.inventory = Bukkit.createInventory(loading, size, text(player,
                config.messages().getString("menu-loading-title", "&8加载中"), Map.of()));
        for (int slot = 0; slot < size; slot++) loading.inventory.setItem(slot, item(player, config.listItem(false, "filler"), Map.of()));
        loading.inventory.setItem(Math.max(4, size / 2 - 5), item(player, new MenuConfiguration.Item(Material.CLOCK,
                config.messages().getString("menu-loading", "Loading..."), List.of(), List.of()), Map.of()));
        show(session, loading);
        if (kind == Kind.TPA) {
            final List<MenuEntry> allPlayers = players(user.getUuid());
            session.allEntries = allPlayers;
            final String needle = playerSearch.toLowerCase(Locale.ROOT);
            final List<MenuEntry> entries = allPlayers.stream()
                    .filter(entry -> entry.name().toLowerCase(Locale.ROOT).contains(needle)).toList();
            final int capacity = config.listSlots(false);
            final int page = MenuView.page(requestedPage, entries.size(), capacity);
            final List<MenuEntry> visible = entries.subList(page * capacity, Math.min(entries.size(), (page + 1) * capacity));
            final var textures = skins == null ? CompletableFuture.<Map<UUID, MenuSkins.Texture>>completedFuture(Map.of())
                    : skins.load(visible, MenuConfiguration.clamp(config.teleports().getInt("menu.skin-fetch-timeout-millis", 1500), 0, 10000));
            watch(session, textures, result -> render(session, kind, entries, page, home, result));
        } else {
            final User identity = User.of(user.getUuid(), user.getName());
            read(session, () -> {
                final List<MenuEntry> entries = kind == Kind.WARPS ? plugin.getDatabase().getWarps().stream()
                        .filter(w -> !plugin.getSettings().getGeneral().isPermissionRestrictWarps() || w.hasPermission(user))
                        .map(MenuEntry::position).sorted(Comparator.comparing(MenuEntry::name, String.CASE_INSENSITIVE_ORDER)).toList()
                    : plugin.getDatabase().getHomes(identity).stream().map(MenuEntry::position)
                        .sorted(Comparator.comparing(MenuEntry::name, String.CASE_INSENSITIVE_ORDER)).toList();
                final MenuDataStore data = plugin.getDatabase().getMenuDataStore();
                final List<UUID> visible;
                if (kind == Kind.DETAIL && home != null) visible = List.of(home.id());
                else if (kind == Kind.HOMES) {
                    final List<MenuEntry> filtered = query.apply(entries);
                    final int capacity = config.homeList().slots().size();
                    final int page = MenuView.page(requestedPage, filtered.size(), capacity);
                    visible = filtered.subList(page * capacity, Math.min(filtered.size(), (page + 1) * capacity))
                            .stream().map(MenuEntry::id).toList();
                } else visible = List.of();
                return new HomeData(entries, visible.isEmpty() ? Map.of() : data.getHomeIcons(identity.getUuid(), visible),
                        kind == Kind.WARPS ? Map.of() : data.getServerAliases());
            }, data -> {
                final List<MenuEntry> entries = data.entries();
                if (kind != Kind.WARPS) homes.remember(user.getUuid(), entries);
                session.allEntries = entries;
                session.icons = data.icons();
                session.serverLabels = serverLabels(entries, data.aliases());
                final MenuEntry selected = home == null ? null : entries.stream().filter(e -> e.id().equals(home.id())).findFirst().orElse(null);
                if (kind == Kind.DETAIL && selected == null) {
                    message(player, "home-not-found", Map.of());
                    finish(session);
                } else if (kind == Kind.SERVERS) renderServers(session, requestedPage);
                else render(session, kind, kind == Kind.WARPS ? entries : query.apply(entries), requestedPage, selected, Map.of());
            });
        }
    }

    private Map<String, String> serverLabels(List<MenuEntry> entries, Map<String, String> aliases) {
        final SortedSet<String> servers = new TreeSet<>();
        entries.forEach(entry -> servers.add(entry.server().toLowerCase(Locale.ROOT)));
        final Map<String, String> names = new HashMap<>();
        for (String server : servers) {
            final String alias = server.equalsIgnoreCase(plugin.getServerName()) && !config.serverAlias().isBlank()
                    ? config.serverAlias() : aliases.getOrDefault(server, "");
            names.put(server, alias.isBlank() ? config.messages().getString("server-unnamed", "Unnamed server") : alias);
        }
        final Map<String, Long> counts = names.values().stream().collect(java.util.stream.Collectors.groupingBy(
                name -> name, java.util.stream.Collectors.counting()));
        final Map<String, Integer> seen = new HashMap<>();
        final Set<String> used = new HashSet<>(names.values());
        for (String server : servers) {
            final String name = names.get(server);
            if (counts.get(name) > 1) {
                String label;
                do { label = name + " (" + seen.merge(name, 1, Integer::sum) + ")"; } while (!used.add(label));
                names.put(server, label);
            }
        }
        return Map.copyOf(names);
    }

    private String serverLabel(Session session, String server) {
        return server == null ? config.messages().getString("servers-all", "All servers")
                : session.serverLabels.getOrDefault(server.toLowerCase(Locale.ROOT),
                config.messages().getString("server-unnamed", "Unnamed server"));
    }

    private Map<String, String> homeValues(Session session, MenuEntry entry) {
        final Map<String, String> values = new HashMap<>(entry.values(config.noDescription()));
        values.put("server", serverLabel(session, entry.server()));
        values.put("icon_state", config.messages().getString(session.icons.containsKey(entry.id()) ? "icon-custom" : "icon-default", ""));
        return values;
    }

    private void renderServers(Session session, int requestedPage) {
        final List<MenuEntry> entries = session.serverLabels.entrySet().stream()
                .sorted(Map.Entry.<String, String>comparingByValue(String.CASE_INSENSITIVE_ORDER).thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> MenuEntry.player(UUID.nameUUIDFromBytes(entry.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        entry.getValue(), entry.getKey())).toList();
        final List<Integer> slots = config.serverContentSlots();
        final int capacity = slots.size();
        final int page = MenuView.page(requestedPage, entries.size(), capacity);
        final int pages = MenuView.pages(entries.size(), capacity);
        final Map<String, String> values = menuValues(session, entries.size(), page, pages);
        final Map<Integer, MenuView.Button> buttons = new HashMap<>();
        final Map<Integer, ItemStack> items = new HashMap<>();
        for (int slot = 0; slot < config.serverSize(); slot++) items.put(slot, item(session.player, config.serverItem("filler"), values));
        slots.forEach(items::remove);
        for (int index = page * capacity; index < Math.min(entries.size(), (page + 1) * capacity); index++) {
            final MenuEntry entry = entries.get(index);
            final long count = session.allEntries.stream().filter(home -> home.server().equalsIgnoreCase(entry.server())).count();
            final int slot = slots.get(index % capacity);
            items.put(slot, item(session.player, config.serverItem(entry.server().equalsIgnoreCase(session.query.server())
                    ? "selected-server" : "server"), Map.of("server", entry.name(), "count", Long.toString(count))));
            buttons.put(slot, new MenuView.Button(List.of("[select_server]"), entry));
        }
        final int bottom = config.serverSize() - 9;
        if (page > 0) addButton(session.player, items, buttons, bottom, config.listItem(false, "previous"), values, "[prev_page]");
        addButton(session.player, items, buttons, bottom + 3, config.serverItem(session.query.server() == null ? "selected-all" : "all"), values, "[all_servers]");
        items.put(bottom + 4, item(session.player, config.serverItem("info"), values));
        addButton(session.player, items, buttons, bottom + 5, config.serverItem("back"), values, "[back]");
        if (page + 1 < pages) addButton(session.player, items, buttons, bottom + 8, config.listItem(false, "next"), values, "[next_page]");
        if (entries.isEmpty()) items.put(emptySlot(slots), item(session.player, config.serverItem("empty"), values));
        final MenuView view = new MenuView(this, session.user.getUuid(), Kind.SERVERS, page,
                pages, entries, null, buttons);
        view.inventory = Bukkit.createInventory(view, config.serverSize(), text(session.player,
                config.messages().getString("servers-title", "Servers ({page}/{pages})"),
                values));
        items.forEach(view.inventory::setItem);
        show(session, view);
    }

    List<MenuEntry> players(UUID viewer) {
        final Map<UUID, MenuEntry> players = new HashMap<>();
        if (plugin.getSettings().getCrossServer().isEnabled()) {
            plugin.getGlobalUserList().forEach((server, users) -> users.forEach(user ->
                    players.put(user.getUuid(), MenuEntry.player(user.getUuid(), user.getName(), server))));
        }
        plugin.getOnlineUserMap().values().stream().filter(u -> !u.isVanished()).forEach(user ->
                players.put(user.getUuid(), MenuEntry.player(user.getUuid(), user.getName(), plugin.getServerName())));
        plugin.getOnlineUserMap().values().stream().filter(OnlineUser::isVanished).forEach(u -> players.remove(u.getUuid()));
        if (!config.teleports().getBoolean("menu.show-self", false)) players.remove(viewer);
        return players.values().stream().sorted(Comparator.comparing(MenuEntry::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    private void render(Session session, Kind kind, List<MenuEntry> entries, int requestedPage,
                        MenuEntry home, Map<UUID, MenuSkins.Texture> textures) {
        final boolean homeMenu = kind == Kind.HOMES || kind == Kind.DETAIL;
        final boolean warp = kind == Kind.WARPS;
        final MenuConfiguration.Layout layout = kind == Kind.DETAIL ? config.homeDetail() : config.homeList();
        final List<Integer> contentSlots = homeMenu ? layout.slots() : config.listContentSlots(warp);
        final int capacity = homeMenu ? Math.max(1, config.homeList().slots().size()) : config.listSlots(warp);
        final int pages = MenuView.pages(entries.size(), capacity);
        final int page = MenuView.page(requestedPage, entries.size(), capacity);
        if (kind == Kind.HOMES) session.homePage = page;
        final Map<String, String> values = menuValues(session, entries.size(), page, pages);
        if (home != null) values.putAll(homeValues(session, home));
        final Map<Integer, MenuView.Button> buttons = new HashMap<>();
        final Map<Integer, ItemStack> items = new HashMap<>();
        final Player player = session.player;
        if (homeMenu) {
            layout.fixed().forEach((slot, definition) -> {
                if (definition.actions().contains("[prev_page]") && page == 0
                        || definition.actions().contains("[next_page]") && page + 1 >= pages) {
                    items.put(slot, item(player, config.listItem(false, "filler"), values));
                    return;
                }
                items.put(slot, item(player, definition, values,
                        home != null && definition.actions().contains("[home_icon]") ? decodeIcon(session, home.id()) : null));
                buttons.put(slot, new MenuView.Button(definition.actions(), home));
            });
        } else {
            for (int slot = 0; slot < config.listSize(warp); slot++) items.put(slot, item(player, config.listItem(warp, "filler"), values));
            contentSlots.forEach(items::remove);
            final int bottom = config.listSize(warp) - 9;
            if (page > 0) addButton(player, items, buttons, bottom, config.listItem(warp, "previous"), values, "[prev_page]");
            if (page + 1 < pages) addButton(player, items, buttons, bottom + 8, config.listItem(warp, "next"), values, "[next_page]");
            addButton(player, items, buttons, bottom + 3, config.listItem(warp, "refresh"), values, "[refresh]");
            addButton(player, items, buttons, bottom + 5, config.listItem(warp, "close"), values, "[close]");
            items.put(bottom + 4, item(player, config.listItem(warp, "info"), values));
            if (kind == Kind.TPA) {
                addButton(player, items, buttons, bottom + 1, config.listItem(false, "search"), values, "[search_players]");
                addButton(player, items, buttons, bottom + 6, config.listItem(false, "clear-search"), values, "[clear_player_search]");
            }
        }
        if (kind != Kind.DETAIL) {
            for (int index = page * capacity; index < Math.min(entries.size(), (page + 1) * capacity); index++) {
                final MenuEntry entry = entries.get(index);
                final int slot = contentSlots.get(index - page * capacity);
                final MenuConfiguration.Item definition = homeMenu ? layout.homeItem() : warp ? config.warpItem(entry.name()) : config.listItem(false, "player");
                final ItemStack stack = item(player, kind == Kind.TPA ? new MenuConfiguration.Item(Material.PLAYER_HEAD,
                        definition.name(), definition.lore(), definition.actions()) : definition,
                        homeMenu ? homeValues(session, entry) : entry.values(config.noDescription()),
                        homeMenu ? decodeIcon(session, entry.id()) : null);
                if (kind == Kind.TPA && stack.getItemMeta() instanceof SkullMeta skull) {
                    final var profile = Bukkit.createPlayerProfile(entry.id(), entry.name());
                    if (textures.containsKey(entry.id())) textures.get(entry.id()).apply(profile);
                    skull.setOwnerProfile(profile);
                    stack.setItemMeta(skull);
                }
                items.put(slot, stack);
                buttons.put(slot, new MenuView.Button(List.of(kind == Kind.TPA ? "[tpa]" : warp ? "[warp]" : "[home]"), entry));
            }
            if (entries.isEmpty() && !homeMenu) items.put(emptySlot(contentSlots), item(player,
                    config.listItem(warp, kind == Kind.TPA && !session.playerSearch.isEmpty() ? "no-match" : "empty"), values));
            if (entries.isEmpty() && homeMenu) items.put(emptySlot(layout.slots()), item(player,
                    new MenuConfiguration.Item(session.allEntries.isEmpty() ? layout.homeItem().material() : Material.GLASS_BOTTLE,
                            config.messages().getString(session.allEntries.isEmpty() ? "homes-empty" : "homes-no-match", "No matching homes"),
                            List.of(), List.of()), values));
        }
        final String title = homeMenu ? layout.title() : config.teleports().getString(warp ? "warp-menu.title" : "menu.title",
                warp ? "&8地标传送" : "&8玩家传送");
        final MenuView view = new MenuView(this, session.user.getUuid(), kind, page, pages, entries, home, buttons);
        view.inventory = Bukkit.createInventory(view, homeMenu ? layout.size() : config.listSize(warp), text(player, title, values));
        items.forEach(view.inventory::setItem);
        show(session, view);
    }

    private static int emptySlot(List<Integer> slots) { return slots.contains(22) ? 22 : slots.get(0); }

    private Map<String, String> menuValues(Session session, int count, int page, int pages) {
        final Map<String, String> values = new HashMap<>();
        values.put("page", Integer.toString(page + 1));
        values.put("pages", Integer.toString(pages));
        values.put("total", Integer.toString(pages));
        values.put("count", Integer.toString(count));
        values.put("total_homes", Integer.toString(session.allEntries.size()));
        final String search = session.kind == Kind.TPA ? session.playerSearch : session.query.search();
        values.put("search", search.isBlank() ? config.messages().getString("search-none", "None") : search);
        values.put("total_players", Integer.toString(session.allEntries.size()));
        values.put("server_filter", serverLabel(session, session.query.server()));
        values.put("search_state", config.messages().getString(search.isBlank() ? "filter-inactive" : "filter-active", ""));
        values.put("filter_state", config.messages().getString(session.query.server() == null ? "filter-inactive" : "filter-active", ""));
        return values;
    }

    private void show(Session session, MenuView view) {
        session.view = view;
        if (session.player.openInventory(view.inventory) == null) forget(session.user.getUuid());
    }

    private void addButton(Player player, Map<Integer, ItemStack> items, Map<Integer, MenuView.Button> buttons, int slot,
                           MenuConfiguration.Item item, Map<String, String> values, String action) {
        items.put(slot, item(player, item, values));
        buttons.put(slot, new MenuView.Button(List.of(action), null));
    }

    private ItemStack item(Player player, MenuConfiguration.Item definition, Map<String, String> values) {
        return item(player, definition, values, null);
    }

    private ItemStack decodeIcon(Session session, UUID home) {
        try {
            final ItemStack item = icons.decode(session.icons.get(home));
            return item == null || item.getType().isAir() ? null : item;
        } catch (RuntimeException error) { return null; }
    }

    private ItemStack item(Player player, MenuConfiguration.Item definition, Map<String, String> values, ItemStack icon) {
        final ItemStack item = icon == null ? new ItemStack(definition.material()) : icon.clone();
        item.setAmount(1);
        final ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(text(player, definition.name(), values));
            meta.setLore(definition.lore().stream().map(line -> text(player, line, values)).toList());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_UNBREAKABLE);
            item.setItemMeta(meta);
        }
        return item;
    }

    private String text(Player player, String input, Map<String, String> values) {
        String value = replace(input, values);
        for (String key : List.of("home_count", "homes", "public_homes", "private_homes", "home_names", "first_home", "last_home", "status")) {
            if (value.contains("%cyuhuskhomes_" + key + "%")) value = value.replace("%cyuhuskhomes_" + key + "%", Objects.toString(placeholder(player.getUniqueId(), key), ""));
        }
        if (plugin.isDependencyAvailable("PlaceholderAPI")) value = PlaceholderAPI.setPlaceholders(player, value);
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    static String replace(String value, Map<String, String> values) {
        // A single pass prevents user input containing another placeholder from being expanded.
        final var matcher = java.util.regex.Pattern.compile("\\{([a-z_]+)}").matcher(value);
        final StringBuffer result = new StringBuffer();
        while (matcher.find()) matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(values.getOrDefault(matcher.group(1), matcher.group())));
        return matcher.appendTail(result).toString();
    }

    void message(Player player, String key, Map<String, String> values) {
        player.sendMessage(text(player, config.messages().getString("prefix", "") + config.messages().getString(key, key), values));
    }

    public void message(org.bukkit.command.CommandSender sender, String key) {
        if (sender instanceof Player player) message(player, key, Map.of());
        else sender.sendMessage(ChatColor.translateAlternateColorCodes('&',
                config.messages().getString("prefix", "") + config.messages().getString(key, key)));
    }

    public void commandMessage(org.bukkit.command.CommandSender sender, String key, String kind) {
        if (!(kind.equals("TPA") || kind.equals("WARPS")) || key.equals("action-failed")) {
            message(sender, key);
            return;
        }
        teleportMessage(sender, switch (key) {
            case "player-only" -> "only-player";
            case "reload-success" -> "reloaded";
            default -> key;
        }, Map.of());
    }

    private void teleportMessage(org.bukkit.command.CommandSender sender, String key, Map<String, String> values) {
        final String message = config.teleports().getString("messages." + key, "");
        if (message.isBlank()) return;
        final String raw = config.teleports().getString("messages.prefix", "") + message;
        sender.sendMessage(sender instanceof Player player ? text(player, raw, values)
                : ChatColor.translateAlternateColorCodes('&', replace(raw, values)));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuView view) || view.manager != this) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !player.getUniqueId().equals(view.viewer)
                || event.getRawSlot() < 0 || event.getRawSlot() >= view.inventory.getSize()
                || (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT)) return;
        final Session session = sessions.get(view.viewer);
        final MenuView.Button button = view.buttons.get(event.getRawSlot());
        if (session == null || session.view != view || button == null || !view.busy.compareAndSet(false, true)) return;
        final boolean right = event.getClick() == ClickType.RIGHT;
        at(session, () -> {
            if (!view.inventory.getViewers().contains(player)) return;
            if (!player.hasPermission(permission(view.kind))) {
                commandMessage(player, "no-permission", view.kind.name());
                finish(session);
                return;
            }
            try { actions(session, view, button, right); }
            finally { view.busy.set(false); }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuView view && view.manager == this) event.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof MenuView view && view.manager == this) {
            final Session session = sessions.get(view.viewer);
            if (session != null && session.view == view) forget(view.viewer);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        forget(event.getPlayer().getUniqueId());
        homes.forget(event.getPlayer().getUniqueId());
    }

    private void actions(Session session, MenuView view, MenuView.Button button, boolean right) {
        for (String action : button.actions()) {
            if (action.startsWith("[sound] ")) {
                try {
                    final String[] args = action.substring(8).trim().split(" +");
                    session.player.playSound(session.player.getLocation(), sounds.resolve(args[0]),
                            args.length > 1 ? Float.parseFloat(args[1]) : 1f, args.length > 2 ? Float.parseFloat(args[2]) : 1f);
                } catch (IllegalArgumentException ignored) { }
                continue;
            }
            if (!current(session)) continue;
            final MenuEntry entry = button.entry();
            switch (action) {
                case "[close]" -> finish(session);
                case "[next_page]" -> {
                    if (view.page + 1 < view.pages) navigate(session, view.kind, view.page + 1, view.home);
                    else message(session.player, "page-last", Map.of());
                }
                case "[prev_page]" -> {
                    if (view.page > 0) navigate(session, view.kind, view.page - 1, view.home);
                    else message(session.player, "page-first", Map.of());
                }
                case "[refresh]" -> navigate(session, view.kind, view.page, view.home);
                case "[back]" -> navigate(session, Kind.HOMES, session.homePage, null);
                case "[search_homes]" -> {
                    if (right) query(session, new HomeQuery("", session.query.server()));
                    else awaitInput(session, null, "search-homes");
                }
                case "[search_players]" -> {
                    if (view.kind != Kind.TPA) break;
                    if (right) searchPlayers(session, "");
                    else awaitInput(session, null, "search-players");
                }
                case "[clear_player_search]" -> { if (view.kind == Kind.TPA) searchPlayers(session, ""); }
                case "[filter_server]" -> {
                    if (right) query(session, new HomeQuery(session.query.search(), null));
                    else navigate(session, Kind.SERVERS, 0, null);
                }
                case "[select_server]" -> { if (entry != null) query(session, new HomeQuery(session.query.search(), entry.server())); }
                case "[all_servers]" -> query(session, new HomeQuery(session.query.search(), null));
                case "[clear_filters]" -> query(session, HomeQuery.ALL);
                case "[home_icon]" -> setIcon(session, entry, right);
                case "[home]" -> {
                    if (right) navigate(session, Kind.DETAIL, view.page, entry);
                    else homeAction(session, entry, "teleport-home", "");
                }
                case "[teleport_home]" -> homeAction(session, entry, "teleport-home", "");
                case "[relocate_home]" -> homeAction(session, entry, "relocate-home", "");
                case "[make_public]" -> homeAction(session, entry, "make-public-home", "");
                case "[make_private]" -> homeAction(session, entry, "make-private-home", "");
                case "[rename_home]" -> awaitInput(session, entry, "rename-home");
                case "[description_home]" -> awaitInput(session, entry, "description-home");
                case "[delete_home]" -> awaitInput(session, entry, "delete-home");
                case "[set_home]" -> createHome(session);
                case "[tpa]" -> {
                    if (entry == null || players(session.user.getUuid()).stream().noneMatch(p -> p.id().equals(entry.id()) && p.name().equals(entry.name()))) {
                        message(session.player, "action-failed", Map.of());
                        break;
                    }
                    if (command(session, config.teleports().getString("menu.tpa-command", "huskhomes:tpa {player}"),
                            Map.of("player", entry.name()), config.teleports().getBoolean("menu.close-after-request", true))) {
                        teleportMessage(session.player, "request-sent", Map.of("player", entry.name()));
                    }
                }
                case "[warp]" -> {
                    if (entry != null) command(session, config.teleports().getString("warp-menu.warp-command", "huskhomes:warp {warp}"),
                            Map.of("warp", entry.safeIdentifier(), "name", entry.name()),
                            config.teleports().getBoolean("warp-menu.close-after-teleport", true));
                }
                default -> { }
            }
        }
    }

    private void detach(Session session) {
        session.view = null;
        session.player.closeInventory();
    }

    private void setIcon(Session session, MenuEntry home, boolean reset) {
        if (home == null) return;
        if (!session.player.hasPermission("huskhomes.command.edithome")) {
            message(session.player, "no-permission", Map.of());
            return;
        }
        String encoded = null;
        if (!reset) {
            final ItemStack held = session.player.getInventory().getItemInMainHand().clone();
            if (held.getType().isAir()) { message(session.player, "icon-empty-hand", Map.of()); return; }
            held.setAmount(1);
            try { encoded = icons.encode(held); }
            catch (RuntimeException error) { message(session.player, "action-failed", Map.of()); return; }
            if (encoded.length() > MenuDataStore.MAX_ICON_LENGTH) { message(session.player, "icon-too-large", Map.of()); return; }
        }
        final String snapshot = encoded;
        detach(session);
        read(session, () -> plugin.getDatabase().getMenuDataStore().setHomeIcon(session.user.getUuid(), home.id(), snapshot), changed -> {
            message(session.player, changed ? reset ? "icon-reset" : "icon-saved" : "icon-unchanged", Map.of());
            navigate(session, Kind.DETAIL, session.homePage, home);
        });
    }

    private void homeAction(Session session, MenuEntry home, String action, String value) {
        if (home == null) return;
        detach(session);
        read(session, () -> plugin.getDatabase().getHome(home.id())
                .filter(h -> h.getOwner().getUuid().equals(session.user.getUuid())).map(MenuEntry::position), found -> {
            if (found.isEmpty() || !found.get().name().equals(home.name())) {
                message(session.player, "home-not-found", Map.of());
                finish(session);
                return;
            }
            command(session, config.homeCommand(action), Map.of("name", found.get().name(), "value", value), true);
        });
    }

    private void createHome(Session session) {
        detach(session);
        final User user = User.of(session.user.getUuid(), session.user.getName());
        read(session, () -> plugin.getDatabase().getHomes(user).stream().map(h -> h.getMeta().getName()).toList(), names -> {
            final String prefix = config.homes().getString("new-home.name-prefix", "home");
            final Set<String> existing = new HashSet<>();
            names.forEach(name -> existing.add(name.toLowerCase(Locale.ROOT)));
            int number = names.size() + 1;
            while (existing.contains((prefix + number).toLowerCase(Locale.ROOT))) number++;
            command(session, config.homeCommand("set-home"), Map.of("name", prefix + number), true);
        });
    }

    private boolean command(Session session, String template, Map<String, String> values, boolean close) {
        if (!session.player.hasPermission(permission(session.kind))) {
            commandMessage(session.player, "no-permission", session.kind.name());
            finish(session);
            return false;
        }
        final Map<String, String> clean = new HashMap<>();
        values.forEach((key, value) -> clean.put(key, value.replaceAll("[\\r\\n\\t]", " ").trim()));
        String command = replace(template, clean).trim();
        if (command.startsWith("/")) command = command.substring(1);
        if (command.isBlank() || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) {
            commandFailed(session);
            finish(session);
            return false;
        }
        homes.forget(session.user.getUuid());
        if (close) finish(session);
        if (session.player.performCommand(command)) return true;
        commandFailed(session);
        return false;
    }

    private void commandFailed(Session session) {
        if (session.kind == Kind.WARPS) teleportMessage(session.player, "warp-command-failed", Map.of());
        else message(session.player, "action-failed", Map.of());
    }

    private void awaitInput(Session session, MenuEntry home, String action) {
        if (home == null && !action.equals("search-homes") && !action.equals("search-players")) return;
        final int page = session.view == null ? 0 : session.view.page;
        detach(session);
        final Input input = new Input(session, home, action, page, System.nanoTime() + TimeUnit.SECONDS.toNanos(config.inputSeconds()));
        inputs.put(session.user.getUuid(), input);
        message(session.player, switch (action) {
            case "rename-home" -> "input-rename";
            case "description-home" -> "input-description";
            case "search-homes" -> "input-search";
            case "search-players" -> "input-player-search";
            default -> "input-delete";
        }, Map.of("home", home == null ? "" : home.name()));
        input.timeout = schedule(session, () -> {
            if (inputs.remove(session.user.getUuid(), input)) {
                message(session.player, "input-timeout", Map.of());
                finish(session);
            }
        }, config.inputSeconds() * 20L);
    }

    /** The platform chat listener passes only immutable identity/text across the owner boundary. */
    public boolean acceptInput(UUID user, String text) {
        final Input input = inputs.remove(user);
        if (input == null) return false;
        if (input.timeout != null) input.timeout.cancel();
        at(input.session, () -> {
            final Session session = input.session;
            if (!session.player.hasPermission(permission(session.kind))) {
                commandMessage(session.player, "no-permission", session.kind.name());
                finish(session);
                return;
            }
            final String value = text.replaceAll("[\\r\\n\\t]", " ").trim();
            if (System.nanoTime() >= input.deadline) {
                message(session.player, "input-timeout", Map.of());
                finish(session);
            } else if (value.equalsIgnoreCase(config.cancelWord())) {
                message(session.player, "input-cancelled", Map.of());
                if (input.isSearch()) navigate(session, session.kind, input.page, null);
                else finish(session);
            } else if (input.isSearch()) {
                final int max = MenuConfiguration.clamp(config.homes().getInt("input.max-search-length", 64), 1, 256);
                if (value.length() > max) {
                    message(session.player, "input-too-long", Map.of("max", Integer.toString(max)));
                    navigate(session, session.kind, input.page, null);
                } else if (input.action.equals("search-players")) searchPlayers(session, value);
                else query(session, new HomeQuery(value, session.query.server()));
            } else if (input.action.equals("delete-home")) {
                if (value.equals(input.home.name())) homeAction(session, input.home, input.action, "");
                else { message(session.player, "delete-cancelled", Map.of()); finish(session); }
            } else {
                final int max = MenuConfiguration.clamp(config.homes().getInt(input.action.equals("rename-home")
                        ? "input.max-name-length" : "input.max-description-length", 80), 1, 4096);
                if (value.isBlank() || (input.action.equals("rename-home") && value.chars().anyMatch(Character::isWhitespace))) {
                    message(session.player, "input-empty", Map.of());
                    finish(session);
                } else if (value.length() > max) {
                    message(session.player, "input-too-long", Map.of("max", Integer.toString(max)));
                    finish(session);
                } else homeAction(session, input.home, input.action, value);
            }
        });
        return true;
    }

    private boolean current(Session session) { return !closed && !plugin.isStopping() && sessions.get(session.user.getUuid()) == session; }
    private void at(Session session, Runnable action) { schedule(session, action, 1); }

    private Task.Sync schedule(Session session, Runnable action, long ticks) {
        final Task.Sync[] reference = new Task.Sync[1];
        final Task.Sync task = plugin.getSyncTask(() -> {
            try { if (current(session) && session.user.isValid()) action.run(); }
            finally { session.tasks.remove(reference[0]); }
        }, session.user, Math.max(1, ticks));
        reference[0] = task;
        session.tasks.add(task);
        if (current(session)) task.run(); else { task.cancel(); session.tasks.remove(task); }
        return task;
    }

    private <T> void read(Session session, Supplier<T> supplier, Consumer<T> consumer) {
        final CompletableFuture<T> future = new CompletableFuture<>();
        final Task.Async task = plugin.getAsyncTask(() -> {
            if (!current(session)) { future.cancel(false); return; }
            try { future.complete(supplier.get()); }
            catch (Throwable error) { future.completeExceptionally(error); }
        }, 0);
        session.tasks.add(task);
        future.whenComplete((result, error) -> { task.cancel(); session.tasks.remove(task); });
        watch(session, future.orTimeout(config.timeoutMillis(), TimeUnit.MILLISECONDS), consumer);
        if (current(session)) task.run(); else future.cancel(false);
    }

    private <T> void watch(Session session, CompletableFuture<T> future, Consumer<T> consumer) {
        session.futures.add(future);
        future.whenComplete((result, error) -> {
            session.futures.remove(future);
            if (!current(session)) return;
            at(session, () -> {
                if (error != null) {
                    plugin.log(Level.WARNING, "Failed to load menu data", error);
                    if (session.kind == Kind.WARPS) teleportMessage(session.player, "warp-load-failed", Map.of());
                    else message(session.player, "action-failed", Map.of());
                    finish(session);
                } else consumer.accept(result);
            });
        });
    }

    private void finish(Session session) {
        forget(session.user.getUuid());
        session.player.closeInventory();
    }

    private void forget(UUID user) {
        final Input input = inputs.remove(user);
        if (input != null && input.timeout != null) input.timeout.cancel();
        final Session session = sessions.remove(user);
        if (session != null) {
            session.tasks.forEach(Task.Base::cancel);
            session.tasks.clear();
            session.futures.forEach(f -> f.cancel(false));
            session.futures.clear();
        }
    }

    @Override
    public void close() {
        closed = true;
        for (Session session : List.copyOf(sessions.values())) {
            forget(session.user.getUuid());
            if (!plugin.isStopping()) plugin.runSync(() -> {
                if (!session.user.isValid()) return;
                final MenuView view = session.view;
                if (view != null && view.inventory.getViewers().contains(session.player)) session.player.closeInventory();
            }, session.user);
        }
        inputs.clear();
        homes.close();
        if (skins != null) skins.close();
        if (expansion != null) expansion.unregister();
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(chat);
    }

    private static String permission(Kind kind) {
        return switch (kind) { case TPA -> "tpamenu.open"; case WARPS -> "tpamenu.warp.open"; default -> "cyuhuskhomes.use"; };
    }

    private static final class Session {
        final Player player;
        final OnlineUser user;
        final Kind kind;
        final HomeQuery query;
        final String playerSearch;
        int homePage;
        List<MenuEntry> allEntries = List.of();
        Map<UUID, String> icons = Map.of();
        Map<String, String> serverLabels = Map.of();
        final Set<Task.Base> tasks = ConcurrentHashMap.newKeySet();
        final Set<CompletableFuture<?>> futures = ConcurrentHashMap.newKeySet();
        MenuView view;
        Session(Player player, OnlineUser user, Kind kind, HomeQuery query, int homePage, String playerSearch) {
            this.player = player; this.user = user; this.kind = kind; this.query = query; this.homePage = homePage;
            this.playerSearch = playerSearch;
        }
    }

    private record HomeData(List<MenuEntry> entries, Map<UUID, String> icons, Map<String, String> aliases) { }

    private static final class Input {
        final Session session;
        final MenuEntry home;
        final String action;
        final int page;
        final long deadline;
        volatile Task.Sync timeout;
        Input(Session session, MenuEntry home, String action, int page, long deadline) {
            this.session = session; this.home = home; this.action = action; this.page = page; this.deadline = deadline;
        }
        boolean isSearch() { return action.equals("search-homes") || action.equals("search-players"); }
    }
}
