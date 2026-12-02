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
import net.william278.huskhomes.command.RtpCommand;
import net.william278.huskhomes.listener.EventListener;
import net.william278.huskhomes.network.Broker;
import net.william278.huskhomes.network.Message;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.random.QueuedRandomTeleportEngine;
import net.william278.huskhomes.random.RandomTeleportEngine;
import net.william278.huskhomes.teleport.Teleport;
import net.william278.huskhomes.util.Task;
import net.william278.huskhomes.user.CommandUser;
import net.william278.huskhomes.user.BukkitUser;
import net.william278.huskhomes.user.OnlineUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Independent RTP Server Selection")
public class BukkitRtpRoutingTests {

    private BukkitHuskHomes plugin;
    private OnlineUser player;
    private RtpCommand command;

    @BeforeEach
    public void setUp() throws ReflectiveOperationException {
        final var server = MockBukkit.mock();
        server.addSimpleWorld("world");
        server.addSimpleWorld("world_nether");
        plugin = MockBukkit.load(BukkitHuskHomes.class);
        player = plugin.getOnlineUser(server.addPlayer());
        command = plugin.getCommand(RtpCommand.class).orElseThrow();
        setField(plugin.getSettings().getCrossServer(), "enabled", true);
        setField(plugin.getSettings().getRtp(), "crossServer", true);
        setField(plugin.getSettings().getRtp(), "randomTargetServers",
                Map.of("remote", List.of("world", "world_nether")));
        setField(plugin.getSettings().getCooldowns(), "enabled", false);
        plugin.setBroker(new Broker(plugin) {
            @Override
            public void initialize() {
            }

            @Override
            protected void send(Message message, OnlineUser sender) {
                fail("Destination validation must not send network messages");
            }

            @Override
            public void close() {
            }
        });
    }

    @AfterEach
    public void tearDown() {
        MockBukkit.unmock();
    }

    @ParameterizedTest(name = "auto={0}, broker={1}, world={2}, target={3}")
    @MethodSource("destinations")
    public void testDestinationRouting(boolean automatic, Broker.Type broker, String world, String target,
                                       String expectedServer, boolean expectedExplicit)
            throws ReflectiveOperationException {
        setField(plugin.getSettings().getRtp(), "autoCrossServer", automatic);
        setField(plugin.getSettings().getCrossServer(), "brokerType", broker);
        final Object destination = validate(world, "local".equals(target) ? plugin.getServerName() : target)
                .orElseThrow();

        assertEquals("local".equals(expectedServer) ? plugin.getServerName() : expectedServer,
                field(destination, "server"));
        assertEquals(expectedExplicit, field(destination, "explicitServer"));
    }

    public static Stream<Arguments> destinations() {
        return Stream.of(
                Arguments.of(false, Broker.Type.REDIS, "world", null, null, false),
                Arguments.of(false, Broker.Type.REDIS, "world_nether", null, null, false),
                Arguments.of(true, Broker.Type.REDIS, "world", null, "remote", false),
                Arguments.of(false, Broker.Type.REDIS, "world", "remote", "remote", true),
                Arguments.of(true, Broker.Type.REDIS, "world", "local", "local", true),
                Arguments.of(false, Broker.Type.PLUGIN_MESSAGE, "world", "remote", "remote", true),
                Arguments.of(true, Broker.Type.PLUGIN_MESSAGE, "world", null, null, false),
                Arguments.of(true, Broker.Type.REDIS, "world", "remote", "remote", true)
        );
    }

    @ParameterizedTest(name = "world={0}, serverPermission={1}, worldPermission={2}, allowed={3}")
    @CsvSource({
            "world, false, false, false",
            "world, true, false, true",
            "world_nether, true, false, false",
            "world_nether, false, true, false",
            "world_nether, true, true, true"
    })
    public void testNonOperatorExplicitDestinationPermissions(String world, boolean serverPermission,
                                                              boolean worldPermission, boolean allowed)
            throws ReflectiveOperationException {
        final var bukkit = ((BukkitUser) player).getPlayer();
        bukkit.setOp(false);
        bukkit.addAttachment(plugin, command.getPermission("remote"), serverPermission);
        bukkit.addAttachment(plugin, command.getPermission("world_nether"), worldPermission);
        assertTrue(player.hasPermission(command.getPermission()));
        assertFalse(player.hasPermission(command.getPermission("other")));
        final Method validate = RtpCommand.class.getDeclaredMethod("validateRtp",
                OnlineUser.class, CommandUser.class, String.class, String.class);
        validate.setAccessible(true);
        final Optional<?> destination = (Optional<?>) validate.invoke(command, player, player, world, "remote");
        assertEquals(allowed, destination.isPresent());
        if (allowed) assertEquals("remote", field(destination.orElseThrow(), "server"));
    }

    @Test
    public void testReloadClosesQueueAndPreservesCustomEngine() throws ReflectiveOperationException {
        final RandomTeleportEngine previous = plugin.getRandomTeleportEngine();
        final Task.Repeating previousTask = (Task.Repeating) field(previous, "refillTask");
        setField(plugin.getSettings().getRtp().getQueue(), "size", 7);
        plugin.reloadRandomTeleportEngine();
        assertNotSame(previous, plugin.getRandomTeleportEngine());
        assertTrue((boolean) field(previous, "closed"));
        final Field cancelled = Task.Base.class.getDeclaredField("cancelled");
        cancelled.setAccessible(true);
        assertTrue(cancelled.getBoolean(previousTask));
        assertEquals(7, field(plugin.getRandomTeleportEngine(), "capacity"));

        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();
        final RandomTeleportEngine custom = new RandomTeleportEngine(plugin, "custom") {
            @Override public void start() { starts.incrementAndGet(); }
            @Override public void close() { closes.incrementAndGet(); }
            @Override public CompletableFuture<Optional<Position>> getRandomPosition(World world, String[] args) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
        };
        final RandomTeleportEngine replaced = plugin.getRandomTeleportEngine();
        plugin.setRandomTeleportEngine(custom);
        assertTrue((boolean) field(replaced, "closed"));
        plugin.reloadRandomTeleportEngine();
        plugin.setRandomTeleportEngine(custom);
        assertSame(custom, plugin.getRandomTeleportEngine());
        assertEquals(1, starts.get());
        assertEquals(0, closes.get());
        plugin.loadRandomTeleportEngine();
        assertEquals(1, closes.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"REDIS", "PLUGIN_MESSAGE"})
    public void testInboundCrossServerRtpConsumesDestinationQueue(String broker) throws ReflectiveOperationException {
        setField(plugin.getSettings().getCrossServer(), "brokerType", Broker.Type.valueOf(broker));
        final World world = plugin.getWorlds().stream().filter(w -> w.getName().equals("world")).findFirst().orElseThrow();
        final AtomicInteger generations = new AtomicInteger();
        final AtomicInteger validations = new AtomicInteger();
        final AtomicInteger continuations = new AtomicInteger();
        // Keep real platform installation and database, but run task boundaries deterministically.
        final HuskHomes destination = (HuskHomes) Proxy.newProxyInstance(HuskHomes.class.getClassLoader(),
                new Class<?>[]{HuskHomes.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "findSafeRtpLocation":
                            return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                        case "findSafeGroundLocation":
                            validations.incrementAndGet();
                            return CompletableFuture.completedFuture(Optional.of(args[0]));
                        case "getRepeatingTask":
                            return new Task.Repeating((HuskHomes) proxy, (Runnable) args[0], 20) {
                                @Override public void run() { }
                            };
                        case "runSync", "runAsync":
                            ((Runnable) args[0]).run();
                            return null;
                        case "fireEvent":
                            // Stop before physical teleport; inspect the real continuation's event below.
                            return null;
                        case "getTeleportEvent":
                            continuations.incrementAndGet();
                            final Teleport teleport = (Teleport) args[0];
                            assertEquals(10d, ((Position) teleport.getTarget()).getX());
                            assertTrue(teleport.getActions().isEmpty(), "Destination must not charge the source transaction again");
                            return method.invoke(plugin, args);
                        default:
                            try {
                                return method.invoke(plugin, args);
                            } catch (InvocationTargetException error) {
                                throw error.getCause();
                            }
                    }
                });
        final QueuedRandomTeleportEngine queue = new QueuedRandomTeleportEngine(destination,
                new RandomTeleportEngine(destination, "test") {
                    @Override public CompletableFuture<Optional<Position>> getRandomPosition(World target, String[] args) {
                        return CompletableFuture.completedFuture(Optional.of(Position.at(
                                generations.incrementAndGet() * 10d, 65, 10, target, plugin.getServerName())));
                    }
                });
        plugin.setRandomTeleportEngine(queue);
        final Method refill = QueuedRandomTeleportEngine.class.getDeclaredMethod("refill", List.class);
        refill.setAccessible(true);
        refill.invoke(queue, List.of(world));
        refill.invoke(queue, List.of(world));
        final Teleport pending = Teleport.builder(destination).teleporter(player).updateLastPosition(false)
                .type(Teleport.Type.RANDOM_TELEPORT).target(Position.at(0, 0, 0, world, plugin.getServerName())).toTeleport();
        plugin.getDatabase().ensureUser(player);
        plugin.getDatabase().setCurrentTeleport(player, pending);
        final EventListener listener = new EventListener(destination) {
            @Override public void register() { }
        };
        final Method inbound = EventListener.class.getDeclaredMethod("handleInboundRandomTeleport", OnlineUser.class, Teleport.class);
        inbound.setAccessible(true);
        inbound.invoke(listener, player, pending);
        assertEquals(1, validations.get());
        assertEquals(1, continuations.get());
        assertEquals(2, generations.get());
        assertTrue(plugin.getDatabase().getCurrentTeleport(player).isEmpty());
        assertEquals(20d, queue.getRandomPosition(world, new String[0]).join().orElseThrow().getX());
        assertEquals(2, generations.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"rtp", "cross_server", "broker"})
    public void testAutomaticSelectionStillRequiresCrossServerSupport(String disabled)
            throws ReflectiveOperationException {
        setField(plugin.getSettings().getRtp(), "autoCrossServer", true);
        setField(plugin.getSettings().getCrossServer(), "brokerType", Broker.Type.REDIS);
        switch (disabled) {
            case "rtp" -> setField(plugin.getSettings().getRtp(), "crossServer", false);
            case "cross_server" -> setField(plugin.getSettings().getCrossServer(), "enabled", false);
            case "broker" -> {
                final Field broker = BukkitHuskHomes.class.getDeclaredField("broker");
                broker.setAccessible(true);
                broker.set(plugin, null);
            }
            default -> throw new IllegalArgumentException(disabled);
        }

        assertNull(field(validate("world", null).orElseThrow(), "server"));
        assertTrue(validate("world", "remote").isEmpty());
    }

    private Optional<?> validate(String world, String target) throws ReflectiveOperationException {
        final Method validate = RtpCommand.class.getDeclaredMethod("validateRtp",
                OnlineUser.class, CommandUser.class, String.class, String.class);
        validate.setAccessible(true);
        return (Optional<?>) validate.invoke(command, player, plugin.getConsole(), world, target);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        final Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        final Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
