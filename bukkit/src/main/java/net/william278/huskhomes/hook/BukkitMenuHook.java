/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.hook;

import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.menu.BukkitMenuManager;
import net.william278.huskhomes.menu.MenuConfiguration;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;

@PluginHook(name = "Built-in menus", register = PluginHook.Register.ON_ENABLE)
public final class BukkitMenuHook extends Hook {
    private final BukkitHuskHomes bukkit;
    private final AtomicBoolean reloading = new AtomicBoolean();
    private volatile BukkitMenuManager manager;
    private volatile boolean closed;

    public BukkitMenuHook(BukkitHuskHomes plugin) { super(plugin); bukkit = plugin; }
    public BukkitMenuManager manager() { return manager; }

    @Override
    public void load() {
        try {
            manager = new BukkitMenuManager(bukkit, prepare());
            manager.register();
        } catch (Exception error) {
            if (manager != null) manager.close();
            throw new IllegalStateException("Failed to load built-in menus", error);
        }
    }

    public void reload(Consumer<Boolean> complete) {
        if (closed || !reloading.compareAndSet(false, true)) { complete.accept(false); return; }
        plugin.supplyAsync(() -> {
            try { return prepare(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        }).whenComplete((settings, error) -> {
            if (closed || bukkit.isStopping()) { reloading.set(false); return; }
            plugin.runSync(() -> {
                try {
                    if (closed || bukkit.isStopping()) { complete.accept(false); return; }
                    if (error != null) {
                        plugin.log(Level.WARNING, "Menu configuration reload failed; keeping current menus", error);
                        complete.accept(false);
                        return;
                    }
                    final BukkitMenuManager next = new BukkitMenuManager(bukkit, settings);
                    manager.close();
                    manager = next;
                    next.register();
                    complete.accept(true);
                } finally { reloading.set(false); }
            });
        });
    }

    private MenuConfiguration prepare() throws Exception {
        final MenuConfiguration settings = MenuConfiguration.load(bukkit);
        if (closed || bukkit.isStopping()) throw new java.util.concurrent.CancellationException("Menus are closing");
        final var data = plugin.getDatabase().getMenuDataStore();
        data.initialize();
        data.setServerAlias(plugin.getServerName(), settings.serverAlias());
        return settings;
    }

    @Override
    public void unload() {
        closed = true;
        if (manager != null) manager.close();
    }
}
