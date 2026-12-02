/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.menu;

import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.jar.JarFile;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ModernMenuCompatibilityTests {
    @ParameterizedTest
    @CsvSource({
            "UI_BUTTON_CLICK,ui.button.click",
            "ENTITY_EXPERIENCE_ORB_PICKUP,entity.experience_orb.pickup",
            "ENTITY_ENDERMAN_TELEPORT,entity.enderman.teleport",
            "BLOCK_NOTE_BLOCK_BASS,block.note_block.bass",
            "minecraft:ui.button.click,ui.button.click"
    })
    void legacyMenuSoundsResolveThroughTheModernKeyedInterface(String input, String expected) {
        final Keyed entry = () -> NamespacedKey.minecraft(expected);
        assertEquals("minecraft:" + expected, new MenuSounds(List.of(entry)).resolve(input));
    }

    @Test
    void sharedBukkitCallsMatchModernClassAndInterfaceKinds() throws Exception {
        final Path compiled = Path.of(BukkitMenuManager.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        final Path root = Path.of(System.getProperty("menu.audit.jar", compiled.toString()));
        final List<String> failures = new ArrayList<>();
        final Map<String, byte[]> classes = new LinkedHashMap<>();
        if (Files.isDirectory(root)) {
            try (var files = Files.walk(root)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                    classes.put(root.relativize(file).toString(), Files.readAllBytes(file));
                }
            }
        } else {
            try (var jar = new JarFile(root.toFile())) {
                for (var entry : jar.stream().filter(e -> e.getName().startsWith("net/william278/huskhomes/")
                        && !e.getName().contains("/libraries/") && e.getName().endsWith(".class")).toList()) {
                    try (var input = jar.getInputStream(entry)) { classes.put(entry.getName(), input.readAllBytes()); }
                }
            }
        }
        assertTrue(classes.size() > 30, "The audit must inspect real compiled plugin classes");
        for (var file : classes.entrySet()) {
            for (var method : ClassFile.of().parse(file.getValue()).methods()) {
                if (method.code().isEmpty()) continue;
                for (var element : method.code().orElseThrow()) {
                    if (!(element instanceof InvokeInstruction call)) continue;
                    final String owner = call.owner().asInternalName().replace('/', '.');
                    if (!owner.startsWith("org.bukkit.")) continue;
                    final Class<?> type = Class.forName(owner, false, getClass().getClassLoader());
                    if (call.isInterface() != type.isInterface()) failures.add(file.getKey()
                            + " -> " + owner + "." + call.name().stringValue());
                }
            }
        }
        assertTrue(failures.isEmpty(), () -> "Incompatible Bukkit invocations: " + failures);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void clickGuardWorksWithModernInventoryView(boolean menu) {
        final var event = new InventoryClickEvent(view(menu), InventoryType.SlotType.CONTAINER,
                0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        new MenuInventoryGuard().click(event);
        assertEquals(menu, event.isCancelled());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dragGuardWorksWithModernInventoryView(boolean menu) {
        final var event = new InventoryDragEvent(view(menu), null, null, false, Map.of());
        new MenuInventoryGuard().drag(event);
        assertEquals(menu, event.isCancelled());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BukkitMenuManager", "MenuInventoryGuard"})
    void sharedMenuBytecodeDoesNotTreatInventoryViewAsAClass(String name) throws Exception {
        try (var input = getClass().getResourceAsStream("/net/william278/huskhomes/menu/" + name + ".class")) {
            assertNotNull(input);
            for (var method : ClassFile.of().parse(input.readAllBytes()).methods()) {
                if (method.code().isEmpty()) continue;
                for (var element : method.code().orElseThrow()) {
                    if (element instanceof InvokeInstruction call) {
                        assertFalse(call.opcode() == Opcode.INVOKEVIRTUAL
                                        && call.owner().asInternalName().equals("org/bukkit/inventory/InventoryView"),
                                name + "." + method.methodName().stringValue() + " uses the old InventoryView class ABI");
                    }
                }
            }
        }
    }

    private InventoryView view(boolean menu) {
        assertTrue(InventoryView.class.isInterface(), "This regression must run against the modern Paper API");
        final var holder = menu
                ? new MenuView(null, UUID.randomUUID(), MenuView.Kind.HOMES, 0, 1, List.of(), null, Map.of())
                : null;
        final Inventory inventory = (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(),
                new Class<?>[]{Inventory.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getHolder")) return holder;
                    throw new AssertionError("Unexpected inventory call: " + method.getName());
                });
        return (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                new Class<?>[]{InventoryView.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> inventory;
                    case "convertSlot" -> args[0];
                    case "getType" -> InventoryType.CHEST;
                    default -> throw new AssertionError("Unexpected view call: " + method.getName());
                });
    }
}
