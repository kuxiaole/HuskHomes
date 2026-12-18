/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.hook;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import cn.lunadeer.dominion.api.DominionAPI;
import cn.lunadeer.dominion.api.dtos.DominionDTO;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.api.BaseHuskHomesAPI;
import net.william278.huskhomes.command.RtpCommand;
import net.william278.huskhomes.listener.EventListener;
import net.william278.huskhomes.network.Broker;
import net.william278.huskhomes.network.Message;
import net.william278.huskhomes.network.Payload;
import net.william278.huskhomes.network.PluginMessageBroker;
import net.william278.huskhomes.database.Database;
import net.william278.huskhomes.event.Event;
import net.william278.huskhomes.event.ITeleportEvent;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.random.NormalDistributionEngine;
import net.william278.huskhomes.random.QueuedRandomTeleportEngine;
import net.william278.huskhomes.random.RandomTeleportEngine;
import net.william278.huskhomes.teleport.Teleport;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.user.CommandUser;
import net.william278.huskhomes.util.Task;
import net.william278.huskhomes.util.TransactionResolver;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DominionHookTests {
    private ServerMock server;
    private BukkitHuskHomes plugin;
    private Plugin dominion;
    private DominionAPI api;
    private Object previousApi;
    private World world;
    private final Set<Integer> claimedX = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        dominion = MockBukkit.createMockPlugin("Dominion");
        api = mock(DominionAPI.class);
        final Field instance = DominionAPI.class.getDeclaredField("instance");
        instance.setAccessible(true);
        previousApi = instance.get(null);
        instance.set(null, api);
        final DominionDTO claim = mock(DominionDTO.class);
        when(api.getDominion(any(org.bukkit.Location.class))).thenAnswer(call ->
                claimedX.contains(((org.bukkit.Location) call.getArgument(0)).getBlockX()) ? claim : null);
        plugin = MockBukkit.load(BukkitHuskHomes.class);
        world = BukkitHuskHomes.Adapter.adapt(server.getWorld("world"));
        // Tests drive their own queue refill deterministically.
        plugin.closeRandomTeleportEngine();
        assertTrue(plugin.getHook(DominionHook.class).isPresent());
    }

    @AfterEach
    void tearDown() throws Exception {
        MockBukkit.unmock();
        final Field instance = DominionAPI.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, previousApi);
    }

    @Test
    void checksResolvedFeetAndHeadAfterSchedulerDelay() {
        final DominionDTO claim = mock(DominionDTO.class);
        when(api.getDominion(any(org.bukkit.Location.class))).thenAnswer(call -> {
            org.bukkit.Location target = call.getArgument(0);
            assertEquals(world.getUuid(), target.getWorld().getUID());
            assertEquals(12.5, target.getX());
            return target.getBlockY() == 66 ? claim : null;
        });
        final var result = plugin.isRtpLocationAllowed(Location.at(12.5, 65, -3.5, world));
        assertFalse(result.isDone());
        verify(api, never()).getDominion(any(org.bukkit.Location.class));
        assertFalse(finish(result));
        verify(api, times(2)).getDominion(any(org.bukkit.Location.class));
    }

    @Test
    void disabledSettingBypassesHookAndUnknownWorldIsRejected() throws Exception {
        assertFalse(finish(plugin.isRtpLocationAllowed(Location.at(10, 65, 10, World.from("unloaded")))));
        set(plugin.getSettings().getRtp(), "avoidDominion", false);
        assertTrue(plugin.isRtpLocationAllowed(Location.at(10, 65, 10, world)).join());
        verify(api, never()).getDominion(any(org.bukkit.Location.class));
    }

    @Test
    void unavailableOrFailingDominionNeverApprovesAClaim() {
        when(api.getDominion(any(org.bukkit.Location.class))).thenThrow(new IllegalStateException("cache unavailable"));
        assertFalse(finish(plugin.isRtpLocationAllowed(Location.at(10, 65, 10, world))));
        server.getPluginManager().disablePlugin(dominion);
        assertFalse(finish(plugin.isRtpLocationAllowed(Location.at(20, 65, 10, world))));
        verify(api, times(1)).getDominion(any(org.bukkit.Location.class));
    }

    @Test
    void unloadCompletesPendingChecksAndPreventsLateApiCalls() {
        final DominionHook old = plugin.getHook(DominionHook.class).orElseThrow();
        final var result = plugin.isRtpLocationAllowed(Location.at(10, 65, 10, world));
        plugin.unloadHooks(PluginHook.Register.ON_ENABLE);
        assertFalse(result.join());
        server.getScheduler().performOneTick();
        verify(api, never()).getDominion(any(org.bukkit.Location.class));
        assertFalse(old.isRtpAllowed(Location.at(10, 65, 10, world)).join());
        assertFalse(plugin.isRtpLocationAllowed(Location.at(10, 65, 10, world)).join());
        plugin.loadHooks(PluginHook.Register.ON_ENABLE);
        plugin.registerHooks(PluginHook.Register.ON_ENABLE);
        assertTrue(finish(plugin.isRtpLocationAllowed(Location.at(10, 65, 10, world))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "redis", "REDIS", "PLUGIN_MESSAGE"})
    void localAndCrossServerRequestsRejectNewClaimsOverCachedPoints(String route) throws Exception {
        final AtomicInteger searches = new AtomicInteger();
        final List<Teleport> teleports = new ArrayList<>();
        final HuskHomes destination = probe(searches, teleports);
        final QueuedRandomTeleportEngine queue = new QueuedRandomTeleportEngine(destination,
                new NormalDistributionEngine(destination));
        plugin.setRandomTeleportEngine(queue);
        claimedX.add(10);
        refill(queue); // 10 is claimed; the normal engine must retry and prepare 20.
        refill(queue); // Prepare 30.
        assertEquals(3, searches.get());
        claimedX.add(20); // Claim created after preparation must invalidate the cached point.

        if (route.equals("local")) {
            assertEquals(40d, finish(queue.getRandomPosition(world, new String[0])).orElseThrow().getX());
        } else if (route.equals("redis")) {
            assertTrue(plugin.getOnlineUsers().isEmpty());
            final List<Message> replies = new ArrayList<>();
            final Broker broker = new Broker(destination) {
                @Override public void initialize() { }
                @Override protected void send(Message message, OnlineUser sender) { replies.add(message); }
                @Override public void close() { }
            };
            final Message request = Message.builder().type(Message.MessageType.REQUEST_RTP_LOCATION)
                    .target(plugin.getServerName(), Message.TargetType.SERVER).payload(Payload.string("world")).build();
            set(request, "sender", "remote-player");
            set(request, "sourceServer", "lobby");
            broker.handleRtpRequestLocation(request);
            server.getScheduler().performTicks(5);
            assertEquals(1, replies.size());
            final Position target = replies.getFirst().getPayload().getPosition().orElseThrow();
            assertEquals(40d, target.getX());
            assertEquals(plugin.getServerName(), target.getServer());
        } else {
            set(plugin.getSettings().getCrossServer(), "enabled", true);
            set(plugin.getSettings().getCrossServer(), "brokerType", Broker.Type.valueOf(route));
            // Invoke only the inbound handler under test; addPlayer would also dispatch a real join.
            final OnlineUser player = testPlayer();
            final Teleport pending = Teleport.builder(destination).teleporter(player).updateLastPosition(false)
                    .type(Teleport.Type.RANDOM_TELEPORT).target(Position.at(0, 0, 0, world, plugin.getServerName())).toTeleport();
            plugin.getDatabase().ensureUser(player);
            plugin.getDatabase().setCurrentTeleport(player, pending);
            final EventListener listener = new EventListener(destination) {
                @Override public void register() { }
            };
            final Method inbound = EventListener.class.getDeclaredMethod("handleInboundTeleport", OnlineUser.class);
            inbound.setAccessible(true);
            inbound.invoke(listener, player);
            server.getScheduler().performTicks(5);
            assertEquals(1, teleports.size());
            assertEquals(40d, ((Position) teleports.getFirst().getTarget()).getX());
            assertTrue(teleports.getFirst().getActions().isEmpty());
            assertTrue(plugin.getDatabase().getCurrentTeleport(player).isEmpty());
        }
        assertEquals(4, searches.get());
        assertEquals(30d, finish(queue.getRandomPosition(world, new String[0])).orElseThrow().getX());
    }

    @Test
    void exhaustedClaimSearchReturnsFailureWithinAttemptLimit() throws Exception {
        final AtomicInteger searches = new AtomicInteger();
        final HuskHomes destination = probe(searches, new ArrayList<>());
        final NormalDistributionEngine engine = new NormalDistributionEngine(destination);
        engine.maxAttempts = 3;
        claimedX.addAll(List.of(10, 20, 30));
        assertTrue(finish(engine.getRandomPosition(world, new String[0])).isEmpty());
        assertEquals(3, searches.get());
        engine.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"RANDOM_TELEPORT", "TELEPORT"})
    void finalCheckRejectsNewClaimsBeforeChargingAndLeavesOtherTeleportsAlone(String type) {
        final HuskHomes destination = immediatePlugin();
        final OnlineUser player = testPlayer();
        final Position target = Position.at(10, 65, 10, world, plugin.getServerName());
        final Teleport teleport = Teleport.builder(destination).teleporter(player).type(Teleport.Type.valueOf(type))
                .updateLastPosition(false).actions(TransactionResolver.Action.RANDOM_TELEPORT)
                .transactionWorld(world).target(target).toTeleport();
        claimedX.add(10); // The point became claimed after selection / while warming up.
        teleport.execute();
        server.getScheduler().performTicks(3);
        if (type.equals("RANDOM_TELEPORT")) {
            verify(player, never()).teleportLocally(any(), anyBoolean());
            verify(destination, never()).performTransaction(any(), any(), any());
        } else {
            verify(player).teleportLocally(eq(target), anyBoolean());
            verify(destination).performTransaction(player, TransactionResolver.Action.RANDOM_TELEPORT, world);
            verify(destination, never()).isRtpLocationAllowed(any());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void redisRepliesRetainRtpTypeAndOnlyCheckClaimsOnDestination(boolean remote) throws Exception {
        final HuskHomes source = immediatePlugin();
        final OnlineUser player = testPlayer();
        set(plugin.getSettings().getCrossServer(), "enabled", true);
        final Database database = mock(Database.class);
        final PluginMessageBroker transport = mock(PluginMessageBroker.class);
        when(source.getDatabase()).thenReturn(database);
        when(source.getBroker()).thenReturn(Optional.of(transport));
        final List<Teleport> teleports = new ArrayList<>();
        when(source.getTeleportEvent(any())).thenAnswer(call -> {
            teleports.add(call.getArgument(0));
            return mock(ITeleportEvent.class);
        });
        final Broker handler = new Broker(source) {
            @Override public void initialize() { }
            @Override protected void send(Message message, OnlineUser sender) { fail("No broker reply expected"); }
            @Override public void close() { }
        };
        final Position target = Position.at(10, 65, 10, world, remote ? "remote" : plugin.getServerName());
        handler.handleRtpLocation(Message.builder().type(Message.MessageType.RTP_LOCATION)
                .target(player.getName(), Message.TargetType.PLAYER).payload(Payload.position(target)).build(), player);
        server.getScheduler().performTicks(3);
        assertEquals(1, teleports.size());
        assertEquals(Teleport.Type.RANDOM_TELEPORT, teleports.getFirst().getType());
        verify(source).performTransaction(player, TransactionResolver.Action.RANDOM_TELEPORT, world);
        if (remote) {
            verify(source, never()).isRtpLocationAllowed(any());
            verify(database).setCurrentTeleport(eq(player), eq(teleports.getFirst()));
            verify(transport).changeServer(player, "remote");
        } else {
            verify(source).isRtpLocationAllowed(target);
            verify(player).teleportLocally(eq(target), anyBoolean());
        }
    }

    @Test
    void commandCompletionDefersTransactionChecksToAsync() throws Exception {
        final HuskHomes destination = immediatePlugin();
        final OnlineUser player = testPlayer();
        final RandomTeleportEngine engine = mock(RandomTeleportEngine.class);
        when(destination.getRandomTeleportEngine()).thenReturn(engine);
        final Position target = Position.at(10, 65, 10, world, plugin.getServerName());
        when(engine.getRandomPosition(any(), any())).thenReturn(CompletableFuture.completedFuture(Optional.of(target)));
        final List<Runnable> async = new ArrayList<>();
        doAnswer(call -> { async.add(call.getArgument(0)); return null; }).when(destination).runAsync(any());
        final RtpCommand command = new RtpCommand(destination) { };
        final Method local = RtpCommand.class.getDeclaredMethod("performLocalRTP",
                OnlineUser.class, CommandUser.class, World.class, String[].class);
        local.setAccessible(true);
        local.invoke(command, player, player, world, new String[0]);
        assertEquals(1, async.size());
        verify(destination, never()).validateTransaction(any(), any(), any());
        claimedX.add(10);
        async.getFirst().run();
        verify(destination).validateTransaction(player, TransactionResolver.Action.RANDOM_TELEPORT, world);
        server.getScheduler().performTicks(3);
        verify(player, never()).teleportLocally(any(), anyBoolean());
        verify(destination, never()).performTransaction(any(), any(), any());
    }

    @Test
    void apiRtpAlsoChecksClaimsBeforeTeleporting() {
        final HuskHomes destination = immediatePlugin();
        final OnlineUser player = testPlayer();
        final RandomTeleportEngine engine = mock(RandomTeleportEngine.class);
        when(destination.getRandomTeleportEngine()).thenReturn(engine);
        final Position target = Position.at(10, 65, 10, world, plugin.getServerName());
        when(engine.getRandomPosition(any(), any())).thenReturn(CompletableFuture.completedFuture(Optional.of(target)));
        claimedX.add(10);
        new BaseHuskHomesAPI(destination) { }.randomlyTeleportPlayerLocally(player, false);
        server.getScheduler().performTicks(3);
        verify(destination).getTeleportEvent(argThat(t -> t.getType() == Teleport.Type.RANDOM_TELEPORT));
        verify(destination).isRtpLocationAllowed(target);
        verify(player, never()).teleportLocally(any(), anyBoolean());
    }

    @SuppressWarnings("unchecked")
    private HuskHomes immediatePlugin() {
        final HuskHomes target = mock(HuskHomes.class);
        when(target.getSettings()).thenReturn(plugin.getSettings());
        when(target.getLocales()).thenReturn(plugin.getLocales());
        when(target.getServerName()).thenReturn(plugin.getServerName());
        when(target.isWorldLoaded(any())).thenAnswer(call -> plugin.isWorldLoaded(call.getArgument(0)));
        when(target.getCommand(any())).thenReturn(Optional.empty());
        when(target.validateTransaction(any(), any(), any())).thenReturn(true);
        when(target.getTeleportEvent(any())).thenReturn(mock(ITeleportEvent.class));
        when(target.isRtpLocationAllowed(any())).thenAnswer(call -> plugin.isRtpLocationAllowed(call.getArgument(0)));
        doAnswer(call -> {
            ((Consumer<Event>) call.getArgument(1)).accept(call.getArgument(0));
            return null;
        }).when(target).fireEvent(any(), any());
        when(target.runAsync(any())).thenAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; });
        when(target.runSync(any())).thenAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; });
        when(target.runSync(any(), any())).thenAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; });
        return target;
    }

    private OnlineUser testPlayer() {
        final OnlineUser player = mock(OnlineUser.class);
        when(player.isValid()).thenReturn(true);
        when(player.getUuid()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("RtpPlayer");
        when(player.getPosition()).thenReturn(Position.at(0, 65, 0, world, plugin.getServerName()));
        return player;
    }

    private HuskHomes probe(AtomicInteger searches, List<Teleport> teleports) {
        return (HuskHomes) Proxy.newProxyInstance(HuskHomes.class.getClassLoader(), new Class<?>[]{HuskHomes.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "findSafeGroundLocation":
                            final Location input = (Location) args[0];
                            return CompletableFuture.completedFuture(Optional.of(input.getY() == 128
                                    ? Location.at(searches.incrementAndGet() * 10d, 65, 10, world) : input));
                        case "findSafeRtpLocation":
                            return InvocationHandler.invokeDefault(proxy, method, args);
                        case "getRepeatingTask":
                            return new Task.Repeating((HuskHomes) proxy, (Runnable) args[0], 20) {
                                @Override public void run() { }
                            };
                        case "runAsync", "runSync":
                            ((Runnable) args[0]).run();
                            return null;
                        case "getTeleportEvent":
                            teleports.add((Teleport) args[0]);
                            return method.invoke(plugin, args);
                        case "fireEvent":
                            return null;
                        default:
                            try {
                                return method.invoke(plugin, args);
                            } catch (InvocationTargetException error) {
                                throw error.getCause();
                            }
                    }
                });
    }

    private void refill(QueuedRandomTeleportEngine queue) throws Exception {
        final Method refill = QueuedRandomTeleportEngine.class.getDeclaredMethod("refill", List.class);
        refill.setAccessible(true);
        refill.invoke(queue, List.of(world));
        server.getScheduler().performTicks(5);
    }

    private <T> T finish(CompletableFuture<T> result) {
        for (int tick = 0; tick < 10 && !result.isDone(); tick++) server.getScheduler().performOneTick();
        assertTrue(result.isDone(), "Check must finish without waiting on a tick thread");
        return result.join();
    }

    private static void set(Object target, String name, Object value) throws Exception {
        final Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
