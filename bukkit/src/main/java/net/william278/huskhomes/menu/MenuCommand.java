/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.hook.BukkitMenuHook;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

public final class MenuCommand extends Command {
    private final BukkitHuskHomes plugin;
    private final String kind;
    private final String admin;

    private MenuCommand(BukkitHuskHomes plugin, String name, List<String> aliases, String kind, String permission, String admin) {
        super(name, switch (kind) {
            case "TPA" -> "玩家传送";
            case "WARPS" -> "地标传送";
            default -> "我的家园";
        }, "/" + name + " [reload]", aliases);
        this.plugin = plugin;
        this.kind = kind;
        this.admin = admin;
        setPermission(permission);
    }

    public static void register(BukkitHuskHomes plugin) {
        plugin.getServer().getPluginManager().registerEvents(new MenuInventoryGuard(), plugin);
        Map.of("tpamenu.open", false, "tpamenu.warp.open", false, "cyuhuskhomes.use", false,
                "tpamenu.reload", true, "cyuhuskhomes.admin", true).forEach((name, admin) -> {
            if (plugin.getServer().getPluginManager().getPermission(name) == null) {
                plugin.getServer().getPluginManager().addPermission(new Permission(name, admin ? PermissionDefault.OP : PermissionDefault.TRUE));
            }
        });
        final var commands = plugin.getMorePaperLib().commandRegistration().getServerCommandMap();
        commands.register("huskhomes", new MenuCommand(plugin, "tpamenu", List.of("xiaolehuskhomesmenu", "xiaoletpamenu", "tpmenu", "tpagui"), "TPA", "tpamenu.open", "tpamenu.reload"));
        commands.register("huskhomes", new MenuCommand(plugin, "warpmenu", List.of("warpui", "warpgui"), "WARPS", "tpamenu.warp.open", "tpamenu.reload"));
        commands.register("huskhomes", new MenuCommand(plugin, "cyuhomes", List.of("chomes", "cyuhuskhomes", "homemenu", "homesmenu"), "HOMES", "cyuhuskhomes.use", "cyuhuskhomes.admin"));
    }

    @Override
    public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
        final var hook = plugin.getHook(BukkitMenuHook.class);
        if (hook.isEmpty() || hook.get().manager() == null) {
            sender.sendMessage("菜单暂不可用，请检查控制台日志。");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission(admin)) { hook.get().manager().commandMessage(sender, "no-permission", kind); return true; }
            final var user = sender instanceof Player player ? plugin.getOnlineUser(player) : null;
            hook.get().reload(success -> {
                final Runnable reply = () -> hook.get().manager().commandMessage(sender, success ? "reload-success" : "action-failed", kind);
                if (user != null) plugin.runSync(reply, user); else plugin.runSync(reply);
            });
            return true;
        }
        if (!(sender instanceof Player player)) { hook.get().manager().commandMessage(sender, "player-only", kind); return true; }
        if (!sender.hasPermission(getPermission())) { hook.get().manager().commandMessage(sender, "no-permission", kind); return true; }
        hook.get().manager().open(player, kind);
        return true;
    }

    @Override
    public @NotNull List<String> tabComplete(@NotNull CommandSender sender, @NotNull String alias, @NotNull String[] args) {
        return args.length == 1 && sender.hasPermission(admin) && "reload".startsWith(args[0].toLowerCase(java.util.Locale.ROOT)) ? List.of("reload") : List.of();
    }
}
