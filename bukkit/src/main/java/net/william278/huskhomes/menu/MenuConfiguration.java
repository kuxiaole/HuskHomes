/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import net.william278.huskhomes.BukkitHuskHomes;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Published only after every file has parsed; configuration objects are never mutated afterwards. */
public record MenuConfiguration(YamlConfiguration teleports, YamlConfiguration homes,
                                YamlConfiguration messages, Layout homeList, Layout homeDetail) {
    private static final Map<String, String> LEGACY = Map.of(
            "teleports.yml", "xiaolehuskhomesmenu/config.yml",
            "homes-settings.yml", "cyuhuskhomes/config.yml",
            "homes.yml", "cyuhuskhomes/menus/homes.yml",
            "home-detail.yml", "cyuhuskhomes/menus/home-detail.yml",
            "messages.yml", "cyuhuskhomes/lang/zh_cn.yml");

    public static MenuConfiguration load(BukkitHuskHomes plugin) throws Exception {
        final Map<String, YamlConfiguration> files = new HashMap<>();
        final Map<Integer, YamlConfiguration> previousStyles = Map.of(
                1, resource(plugin, "menus/style-v1.yml"), 2, resource(plugin, "menus/style-v2.yml"),
                3, resource(plugin, "menus/style-v3.yml"));
        for (String name : LEGACY.keySet()) {
            final String resource = "menus/" + name;
            final File target = new File(plugin.getDataFolder(), resource);
            if (!target.exists()) {
                final File legacy = new File(plugin.getDataFolder().getParentFile(), LEGACY.get(name));
                if (legacy.isFile()) {
                    Files.createDirectories(target.toPath().getParent());
                    Files.copy(legacy.toPath(), target.toPath());
                } else {
                    plugin.saveResource(resource, false);
                }
            }
            final YamlConfiguration yaml = new YamlConfiguration();
            yaml.options().parseComments(true);
            yaml.load(target);
            final YamlConfiguration defaults = resource(plugin, resource);
            final int styleVersion = defaults.getInt("style-version", 0);
            if (styleVersion > yaml.getInt("style-version", 0)) {
                final int previousVersion = Math.max(1, yaml.getInt("style-version", 1));
                final var backup = target.toPath().resolveSibling(name + ".style-v" + previousVersion + ".bak");
                if (!Files.exists(backup)) Files.copy(target.toPath(), backup);
                final ConfigurationSection previous = previousStyles.get(previousVersion)
                        .getConfigurationSection(name.replace(".yml", ""));
                if (name.equals("homes.yml") && "&8cyuhomes | 我的家 ({page}/{total})".equals(yaml.getString("title"))
                        || name.equals("home-detail.yml") && "&8cyuhomes | {home_name}".equals(yaml.getString("title"))) {
                    yaml.set("title", defaults.getString("title"));
                }
                if (name.equals("messages.yml") && "&f[&bcyuhomes&f] ".equals(yaml.getString("prefix"))) {
                    yaml.set("prefix", defaults.getString("prefix"));
                }
                if (previous != null) {
                    for (String key : previous.getKeys(true)) {
                        if (!previous.isConfigurationSection(key) && !defaults.contains(key)
                                && Objects.equals(yaml.get(key), previous.get(key))) yaml.set(key, null);
                    }
                }
                for (String key : defaults.getKeys(true)) {
                    if (defaults.isConfigurationSection(key)) continue;
                    final boolean missing = !yaml.contains(key, true);
                    if (missing || previous != null && previous.contains(key) && Objects.equals(yaml.get(key), previous.get(key))) {
                        yaml.set(key, defaults.get(key));
                        if (missing) yaml.setComments(key, defaults.getComments(key));
                    }
                }
                yaml.set("style-version", styleVersion);
                yaml.save(target);
            }
            yaml.setDefaults(defaults);
            if (name.equals("homes-settings.yml") && !yaml.contains("server-alias", true)) {
                yaml.set("server-alias", "");
                yaml.setComments("server-alias", yaml.getDefaults().getComments("server-alias"));
                yaml.save(target);
            }
            files.put(name, yaml);
        }
        return new MenuConfiguration(files.get("teleports.yml"), files.get("homes-settings.yml"),
                files.get("messages.yml"), Layout.read(files.get("homes.yml"), true),
                Layout.read(files.get("home-detail.yml"), false));
    }

    private static YamlConfiguration resource(BukkitHuskHomes plugin, String name) throws Exception {
        try (var input = Objects.requireNonNull(plugin.getResource(name))) {
            final var yaml = new YamlConfiguration();
            yaml.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            return yaml;
        }
    }

    public int timeoutMillis() { return clamp(teleports.getInt("warp-menu.load-timeout-millis", 5000), 100, 30000); }
    public int inputSeconds() { return clamp(homes.getInt("input.timeout-seconds", 30), 1, 300); }
    public String homeCommand(String action) { return homes.getString("commands." + action, ""); }
    public String cancelWord() { return homes.getString("input.cancel-word", "cancel"); }
    public String noDescription() { return teleports.getString("warp-menu.no-description", ""); }
    public String serverAlias() { return homes.getString("server-alias", "").trim(); }
    public int listSize(boolean warp) {
        return (clamp(teleports.getInt((warp ? "warp-menu" : "menu") + ".size", 54), 18, 54) + 8) / 9 * 9;
    }
    public int listSlots(boolean warp) {
        return listContentSlots(warp).size();
    }
    public List<Integer> listContentSlots(boolean warp) {
        return contentSlots(listSize(warp), teleports.getInt(warp ? "warp-menu.warp-slots" : "menu.player-slots", 28),
                teleports.getBoolean((warp ? "warp-menu" : "menu") + ".content-border", true));
    }
    public int serverSize() { return clamp(teleports.getInt("server-menu.size", 54) / 9, 2, 6) * 9; }
    public List<Integer> serverContentSlots() {
        return contentSlots(serverSize(), teleports.getInt("server-menu.slots", 28),
                teleports.getBoolean("server-menu.content-border", true));
    }
    private static List<Integer> contentSlots(int size, int limit, boolean border) {
        final List<Integer> slots = new ArrayList<>();
        final boolean framed = border && size >= 27;
        for (int slot = 0; slot < size - 9; slot++) {
            if (!framed || slot >= 9 && slot % 9 > 0 && slot % 9 < 8) slots.add(slot);
        }
        return List.copyOf(slots.subList(0, clamp(limit, 1, slots.size())));
    }
    public Item listItem(boolean warp, String name) {
        return configuredItem((warp ? "warp-menu.items." : "items.") + name);
    }
    public Item serverItem(String name) { return configuredItem("server-menu.items." + name); }
    private Item configuredItem(String path) {
        final Item fallback = Item.read(teleports.getDefaults() == null ? null : teleports.getDefaults().getConfigurationSection(path),
                new Item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), List.of()));
        return Item.read(teleports.getConfigurationSection(path), fallback);
    }
    public Item warpItem(String name) {
        final ConfigurationSection overrides = teleports.getConfigurationSection("warp-menu.warps");
        final Object override = overrides == null ? null : overrides.getValues(false).get(name);
        return Item.read(override instanceof ConfigurationSection section ? section : null, listItem(true, "warp"));
    }
    public static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }

    public record Item(Material material, String name, List<String> lore, List<String> actions) {
        public static Item read(ConfigurationSection section, Item fallback) {
            if (section == null) return fallback;
            final Material material = Material.matchMaterial(section.getString("material", fallback.material().name()));
            return new Item(material == null || material.isAir() || !material.isItem() ? fallback.material() : material,
                    section.getString("name", fallback.name()),
                    section.contains("lore") ? List.copyOf(section.getStringList("lore")) : fallback.lore(),
                    section.contains("actions") ? List.copyOf(section.getStringList("actions")) : fallback.actions());
        }
    }

    public record Layout(String title, int size, Map<Integer, Item> fixed, List<Integer> slots, Item homeItem) {
        public static Layout read(YamlConfiguration yaml, boolean list) {
            final int rows = clamp(yaml.getInt("rows", 6), 1, 6);
            final List<String> lines = yaml.getStringList("layout");
            final List<Integer> slots = new ArrayList<>();
            final Map<Integer, Item> fixed = new HashMap<>();
            final Item fallback = new Item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), List.of());
            for (int row = 0; row < Math.min(rows, lines.size()); row++) {
                final String line = lines.get(row);
                for (int col = 0; col < Math.min(9, line.length()); col++) {
                    final String key = String.valueOf(line.charAt(col));
                    final int slot = row * 9 + col;
                    if (key.equals("*")) slots.add(slot);
                    else if (yaml.isConfigurationSection("items." + key)) {
                        final Item defaults = Item.read(yaml.getDefaults() == null ? null
                                : yaml.getDefaults().getConfigurationSection("items." + key), fallback);
                        fixed.put(slot, Item.read(yaml.getConfigurationSection("items." + key), defaults));
                    }
                }
            }
            if (list && slots.isEmpty()) throw new IllegalArgumentException("Home menu layout must contain at least one * slot");
            final Map<String, String> controls = list
                    ? Map.of("Q", "[search_homes]", "F", "[filter_server]", "C", "[clear_filters]")
                    : Map.of("I", "[home_icon]");
            // Supply new controls to imported/custom layouts without overwriting existing action buttons.
            for (String key : controls.keySet().stream().sorted().toList()) {
                final String action = controls.get(key);
                if (fixed.values().stream().anyMatch(item -> item.actions().contains(action))) continue;
                final ConfigurationSection definition = yaml.getConfigurationSection("items." + key);
                if (definition == null) continue;
                Item control = Item.read(definition, fallback);
                if (!control.actions().contains(action) && yaml.getDefaults() != null) {
                    control = Item.read(yaml.getDefaults().getConfigurationSection("items." + key), fallback);
                }
                if (!control.actions().contains(action)) continue;
                int target = -1;
                for (int slot = rows * 9 - 1; slot >= 0; slot--) {
                    if (!slots.contains(slot) && (!fixed.containsKey(slot) || fixed.get(slot).actions().isEmpty())) {
                        target = slot;
                        break;
                    }
                }
                if (target < 0 && slots.size() > 1) target = slots.remove(slots.size() - 1);
                if (target < 0) throw new IllegalArgumentException("Home menu layout has no room for " + action);
                fixed.put(target, control);
            }
            return new Layout(yaml.getString("title", list ? "&8我的家园" : "&8家园设置"), rows * 9, Map.copyOf(fixed), List.copyOf(slots),
                    Item.read(yaml.getConfigurationSection("home-item"), new Item(Material.CYAN_BED,
                            "{home_name}", List.of("{description}"), List.of())));
        }
    }
}
