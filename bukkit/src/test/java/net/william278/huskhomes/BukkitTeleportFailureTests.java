package net.william278.huskhomes;

import be.seeseemelk.mockbukkit.MockBukkit;
import net.kyori.adventure.text.Component;
import net.william278.huskhomes.command.BackCommand;
import net.william278.huskhomes.command.SpawnCommand;
import net.william278.huskhomes.config.Spawn;
import net.william278.huskhomes.database.Database;
import net.william278.huskhomes.event.ITeleportEvent;
import net.william278.huskhomes.event.ITeleportWarmupEvent;
import net.william278.huskhomes.network.PluginMessageBroker;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.PositionMeta;
import net.william278.huskhomes.position.Warp;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.teleport.Teleport;
import net.william278.huskhomes.teleport.TeleportationException;
import net.william278.huskhomes.teleport.TimedTeleport;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.util.TransactionResolver;
import net.william278.huskhomes.util.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BukkitTeleportFailureTests {

    private BukkitHuskHomes platform;
    private HuskHomes plugin;
    private OnlineUser player;
    private Database database;
    private World world;
    private final Queue<Runnable> asyncTasks = new ArrayDeque<>();
    private final Queue<Runnable> entityTasks = new ArrayDeque<>();

    @BeforeEach
    void setUp() throws Exception {
        final var server = MockBukkit.mock();
        world = BukkitHuskHomes.Adapter.adapt(server.addSimpleWorld("MineKU_SRE"));
        platform = MockBukkit.load(BukkitHuskHomes.class);
        plugin = mock(HuskHomes.class);
        database = mock(Database.class);
        player = mock(OnlineUser.class);
        when(plugin.getPlugin()).thenReturn(plugin);
        when(plugin.getSettings()).thenReturn(platform.getSettings());
        when(plugin.getLocales()).thenReturn(platform.getLocales());
        when(plugin.getServerName()).thenReturn("sre");
        when(plugin.getDatabase()).thenReturn(database);
        when(plugin.isWorldLoaded(any())).thenAnswer(call -> platform.isWorldLoaded(call.getArgument(0)));
        when(plugin.getCommand(BackCommand.class)).thenReturn(Optional.of(new BackCommand(plugin) { }));
        when(plugin.validateTransaction(any(), any(), any())).thenReturn(true);
        when(plugin.getTeleportEvent(any())).thenReturn(mock(ITeleportEvent.class));
        when(plugin.isRtpLocationAllowed(any())).thenReturn(CompletableFuture.completedFuture(true));
        when(player.isValid()).thenReturn(true);
        when(player.hasPermission(anyString())).thenReturn(true);
        when(player.getName()).thenReturn("SpawnPlayer");
        when(player.getUuid()).thenReturn(UUID.randomUUID());
        when(player.getPosition()).thenReturn(position(world, "sre"));
        doCallRealMethod().when(plugin).fireEvent(any(), any());
        when(plugin.runSync(any())).thenAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; });
        when(plugin.runAsync(any())).thenAnswer(call -> { asyncTasks.add(call.getArgument(0)); return null; });
        when(plugin.runSync(any(), any())).thenAnswer(call -> {
            assertSame(player, call.getArgument(1), "Messages must return to the executor's entity scheduler");
            entityTasks.add(call.getArgument(0));
            return null;
        });
        set(plugin.getSettings().getCrossServer(), "enabled", true);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void spawnWithMissingLocalWorldReportsErrorWithoutTransactions() {
        final Position staleSpawn = position(World.from("MineKU"), "sre");
        when(plugin.getServerSpawn()).thenReturn(Optional.of(new Spawn(staleSpawn)));
        when(plugin.getSpawn()).thenCallRealMethod();
        new SpawnCommand(plugin) { }.execute(player, new String[0]);
        assertEquals(1, asyncTasks.size(), "Execute the callback after the command has returned");
        drainAsync();
        verify(plugin, never()).performTransaction(any(), any(), any());
        verifyNoInteractions(database);
        verify(player, never()).teleportLocally(any(), anyBoolean());
        verify(player, never()).handleInvulnerability();
        verify(player, never()).playSound(anyString());
        verify(player, never()).sendMessage(any(Component.class));
        verify(plugin).log(eq(Level.WARNING), contains("destination world 'MineKU'"));
        assertEquals(1, entityTasks.size());
        entityTasks.remove().run();
        verify(player).sendMessage(plugin.getLocales().getLocale("error_invalid_world").orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"uuid", "name"})
    void existingWorldSupportsUuidAndNameFallback(String match) {
        final World saved = match.equals("uuid") ? World.from("old_world_name", world.getUuid())
                : World.from(world.getName(), UUID.randomUUID());
        final Position target = position(saved, "sre");
        teleport(target, Teleport.Type.TELEPORT).execute();
        drainAsync();
        verify(plugin).performTransaction(player, TransactionResolver.Action.SPAWN_TELEPORT, null);
        verify(database).setLastPosition(player, player.getPosition());
        verify(player).teleportLocally(eq(target), anyBoolean());
        verify(player).handleInvulnerability();
        assertTrue(entityTasks.isEmpty());
    }

    @Test
    void cancelledEventDoesNotCheckOrCharge() {
        when(plugin.fireIsCancelled(any())).thenReturn(true);
        teleport(position(World.from("absent"), "sre"), Teleport.Type.TELEPORT).execute();
        assertTrue(asyncTasks.isEmpty());
        verify(plugin, never()).isWorldLoaded(any());
        verify(plugin, never()).performTransaction(any(), any(), any());
        verifyNoInteractions(database);
    }

    @Test
    void remoteDestinationDoesNotNeedALocalWorld() {
        final var broker = mock(PluginMessageBroker.class);
        when(plugin.getBroker()).thenReturn(Optional.of(broker));
        final Teleport teleport = teleport(position(World.from("lobby_world"), "lobby"), Teleport.Type.TELEPORT);
        teleport.execute();
        drainAsync();
        verify(plugin, never()).isWorldLoaded(any());
        verify(database).setCurrentTeleport(player, teleport);
        verify(broker).changeServer(player, "lobby");
        verify(player, never()).teleportLocally(any(), anyBoolean());
        assertTrue(entityTasks.isEmpty());
    }

    @Test
    void globalSpawnUsesWarpServerInsteadOfLocalSpawn() throws Exception {
        set(plugin.getSettings().getCrossServer().getGlobalSpawn(), "enabled", true);
        final Warp spawn = Warp.from(position(World.from("lobby_world"), "lobby"),
                PositionMeta.create("spawn", ""));
        when(database.getWarp(plugin.getSettings().getCrossServer().getGlobalSpawn().getWarpName()))
                .thenReturn(Optional.of(spawn));
        when(plugin.getSpawn()).thenCallRealMethod();
        final var broker = mock(PluginMessageBroker.class);
        when(plugin.getBroker()).thenReturn(Optional.of(broker));
        new SpawnCommand(plugin) { }.execute(player, new String[0]);
        drainAsync();
        verify(plugin, never()).getServerSpawn();
        verify(plugin, never()).isWorldLoaded(any());
        verify(broker).changeServer(player, "lobby");
        assertTrue(entityTasks.isEmpty());
    }

    @Test
    void disabledCrossServerChecksWorldLocallyEvenWithRemoteServerId() throws Exception {
        set(plugin.getSettings().getCrossServer(), "enabled", false);
        teleport(position(World.from("lobby_world"), "lobby"), Teleport.Type.TELEPORT).execute();
        drainAsync();
        verify(plugin, never()).performTransaction(any(), any(), any());
        verifyNoInteractions(database);
        assertEquals(1, entityTasks.size());
    }

    @Test
    void rtpWarmupRevalidatesOffTheEntityTickAndReleasesReservation() {
        when(player.hasPermission(TimedTeleport.BYPASS_PERMISSION)).thenReturn(false);
        when(player.getMaxTeleportWarmup(anyInt())).thenReturn(1);
        when(plugin.getCurrentlyOnWarmup()).thenReturn(new HashSet<>());
        when(plugin.getWarmupDamagedUsers()).thenReturn(new HashSet<>());
        when(plugin.getTeleportWarmupEvent(any(), anyInt())).thenReturn(mock(ITeleportWarmupEvent.class));
        final Task.Repeating timer = mock(Task.Repeating.class);
        when(plugin.getRepeatingTask(any(), eq(player), eq(20L))).thenReturn(timer);
        final TimedTeleport teleport = Teleport.builder(plugin).teleporter(player)
                .type(Teleport.Type.RANDOM_TELEPORT).target(position(world, "sre"))
                .actions(TransactionResolver.Action.RANDOM_TELEPORT).transactionWorld(world).toTimedTeleport();
        teleport.execute();
        drainAsync();
        teleport.run();
        teleport.run();
        verify(timer).cancel();
        verify(plugin, times(1)).validateTransaction(player, TransactionResolver.Action.RANDOM_TELEPORT, world);
        assertTrue(plugin.getCurrentlyOnWarmup().contains(player.getUuid()));
        assertEquals(1, asyncTasks.size());
        drainAsync();
        verify(plugin, times(2)).validateTransaction(player, TransactionResolver.Action.RANDOM_TELEPORT, world);
        assertTrue(plugin.getCurrentlyOnWarmup().isEmpty());
        verify(player).teleportLocally(any(), anyBoolean());
    }

    @Test
    void rtpContinuationHandlesMissingWorldBeforeCharging() {
        teleport(position(World.from("absent"), "sre"), Teleport.Type.RANDOM_TELEPORT).execute();
        drainAsync();
        verify(plugin).isRtpLocationAllowed(any());
        verify(plugin, never()).performTransaction(any(), any(), any());
        verifyNoInteractions(database);
        assertEquals(1, entityTasks.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TELEPORT", "RANDOM_TELEPORT"})
    void platformTeleportFailureIsHandledInsideDelayedCallback(String type) {
        doThrow(new TeleportationException(TeleportationException.Type.WORLD_NOT_FOUND, plugin))
                .when(player).teleportLocally(any(), anyBoolean());
        teleport(position(world, "sre"), Teleport.Type.valueOf(type)).execute();
        drainAsync();
        verify(player, never()).handleInvulnerability();
        verify(player, never()).playSound(anyString());
        assertEquals(1, entityTasks.size());
        entityTasks.remove().run();
        verify(player).sendMessage(plugin.getLocales().getLocale("error_invalid_world").orElseThrow());
    }

    @Test
    void localPlayerTargetFailureIsHandledInsideDelayedCallback() {
        doThrow(new TeleportationException(TeleportationException.Type.ILLEGAL_TARGET_COORDINATES, plugin))
                .when(player).teleportLocally(any(), anyBoolean());
        Teleport.builder(plugin).teleporter(player).target("@s").toTeleport().execute();
        drainAsync();
        verify(player, never()).handleInvulnerability();
        assertEquals(1, entityTasks.size());
        entityTasks.remove().run();
        verify(player).sendMessage(plugin.getLocales().getLocale("error_illegal_target_coordinates").orElseThrow());
    }

    @Test
    void unexpectedCallbackFailureRemainsVisible() {
        final IllegalStateException failure = new IllegalStateException("database unavailable");
        doThrow(failure).when(plugin).performTransaction(any(), any(), any());
        teleport(position(world, "sre"), Teleport.Type.TELEPORT).execute();
        assertSame(failure, assertThrows(IllegalStateException.class, () -> asyncTasks.remove().run()));
        verify(player, never()).teleportLocally(any(), anyBoolean());
        assertTrue(entityTasks.isEmpty());
    }

    private Teleport teleport(Position target, Teleport.Type type) {
        return Teleport.builder(plugin).teleporter(player).target(target).type(type)
                .actions(TransactionResolver.Action.SPAWN_TELEPORT).toTeleport();
    }

    private Position position(World target, String server) {
        return Position.at(10, 65, 10, target, server);
    }

    private void drainAsync() {
        while (!asyncTasks.isEmpty()) assertDoesNotThrow(asyncTasks.remove()::run);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        final Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
