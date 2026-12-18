/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.random;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.World;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.plugin.PluginDescriptionFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class BukkitRtpChunkTests {
    private ServerMock server;
    private ChunkPlugin plugin;
    private World world;
    private Chunk chunk;
    private ChunkSnapshot snapshot;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        final var loaded = server.addSimpleWorld("world");
        world = BukkitHuskHomes.Adapter.adapt(loaded);
        plugin = MockBukkit.loadWith(ChunkPlugin.class,
                new PluginDescriptionFile("HuskHomes", "4.11-test", ChunkPlugin.class.getName()));
        plugin.closeRandomTeleportEngine();
        chunk = mock(Chunk.class);
        snapshot = mock(ChunkSnapshot.class);
        when(chunk.getWorld()).thenReturn(loaded);
        when(chunk.isLoaded()).thenReturn(true);
        when(chunk.getChunkSnapshot()).thenReturn(snapshot);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void timeoutWhileLoadingKeepsNativeRequestAndSkipsLateSnapshot() throws Exception {
        final var field = plugin.getSettings().getRtp().getClass().getDeclaredField("diagnostics");
        field.setAccessible(true);
        field.set(plugin.getSettings().getRtp(), true);
        final RtpSearch search = new RtpSearch(plugin, world, RtpSearch.Source.REFILL, false);
        final var work = search.check(Location.at(-0.5, 128, -16.1, world));
        assertEquals(0, plugin.loads);
        tick();
        assertEquals(1, plugin.loads);
        assertTrue(plugin.tracedBeforeLoad);
        assertEquals(1, plugin.getSnapshotRequests().size());
        search.response.completeExceptionally(new TimeoutException());
        assertFalse(work.isDone());
        assertFalse(plugin.load.isDone());
        plugin.load.complete(chunk);
        tick();
        assertTrue(work.isCompletedExceptionally());
        assertTrue(plugin.getSnapshotRequests().isEmpty());
        verify(chunk, never()).getChunkSnapshot();
        assertTrue(plugin.trace.stream().anyMatch(line -> line.contains("event=timeout")));
        assertTrue(plugin.trace.stream().anyMatch(line -> line.contains("event=late-chunk-load-success")));
    }

    @Test
    void cancellationBeforeGlobalTaskPreventsSubmission() {
        final RtpSearch search = new RtpSearch(plugin, world, RtpSearch.Source.REFILL, false);
        final var work = search.check(Location.at(5, 128, 6, world));
        search.response.cancel(false);
        tick();
        assertTrue(work.isDone());
        assertEquals(0, plugin.loads);
    }

    @Test
    void sameNameWithDifferentWorldIdCannotReceiveStaleRefill() throws Exception {
        final var old = World.from(world.getName());
        final RtpSearch search = new RtpSearch(plugin, old, RtpSearch.Source.REFILL, false);
        final var work = search.check(Location.at(5, 128, 6, old));
        tick();
        assertEquals(0, plugin.loads);
        assertTrue(work.get(2, TimeUnit.SECONDS).isEmpty());
    }

    @Test
    void cancellationAfterLoadRetiresPendingRegionTask() {
        final RtpSearch search = new RtpSearch(plugin, world, RtpSearch.Source.LOCAL, true);
        final var work = search.check(Location.at(5, 128, 6, world));
        tick();
        plugin.load.complete(chunk);
        assertFalse(work.isDone());
        search.response.cancel(false);
        assertTrue(work.isDone());
        assertTrue(plugin.getSnapshotRequests().isEmpty());
        tick();
        verify(chunk, never()).getChunkSnapshot();
    }

    @Test
    void snapshotOnlyRunsOnScheduledTickAndTerrainSearchUsesTheSnapshot() throws Exception {
        final RtpSearch search = new RtpSearch(plugin, world, RtpSearch.Source.LOCAL, false);
        final var work = search.check(Location.at(5, 128, 6, world));
        tick();
        when(snapshot.getHighestBlockYAt(anyInt(), anyInt())).thenReturn(64);
        when(snapshot.getBlockType(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                (int) call.getArgument(1) == 64 ? Material.STONE : Material.AIR);
        CompletableFuture.runAsync(() -> plugin.load.complete(chunk)).get(5, TimeUnit.SECONDS);
        verify(chunk, never()).getChunkSnapshot();
        tick();
        verify(chunk).getChunkSnapshot();
        assertEquals(65, work.get(5, TimeUnit.SECONDS).orElseThrow().getY());
        assertTrue(plugin.getSnapshotRequests().isEmpty());
    }

    @Test
    void worldCeilingDoesNotReadOutsideSnapshot() throws Exception {
        final var work = plugin.findSafeGroundLocation(Location.at(5, 128, 6, world));
        tick();
        final int ceiling = chunk.getWorld().getMaxHeight() - 1;
        when(snapshot.getHighestBlockYAt(anyInt(), anyInt())).thenReturn(ceiling);
        plugin.load.complete(chunk);
        tick();
        assertTrue(work.get(5, TimeUnit.SECONDS).isEmpty());
        verify(snapshot, never()).getBlockType(anyInt(), anyInt(), anyInt());
    }

    @Test
    void unloadedChunkIsNeverSynchronouslyReloaded() {
        final RtpSearch search = new RtpSearch(plugin, world, RtpSearch.Source.REFILL, false);
        final var work = search.check(Location.at(5, 128, 6, world));
        tick();
        plugin.load.complete(chunk);
        when(chunk.isLoaded()).thenReturn(false);
        tick();
        verify(chunk, never()).getChunkSnapshot();
        assertTrue(work.isCompletedExceptionally());
        assertTrue(plugin.getSnapshotRequests().isEmpty());
    }

    @Test
    void disableDropsLateChunkWithoutReadingIt() {
        final var request = plugin.getChunkSnapshot(new org.bukkit.Location(chunk.getWorld(), 0, 128, 0));
        server.getPluginManager().disablePlugin(plugin);
        assertTrue(request.isCancelled());
        assertTrue(plugin.getSnapshotRequests().isEmpty());
        assertTrue(plugin.load.complete(chunk));
        tick();
        verify(chunk, never()).getChunkSnapshot();
    }

    private void tick() {
        server.getScheduler().performOneTick();
    }

    public static class ChunkPlugin extends BukkitHuskHomes {
        final CompletableFuture<Chunk> load = new CompletableFuture<>();
        final List<String> trace = new CopyOnWriteArrayList<>();
        int loads;
        boolean tracedBeforeLoad;

        @Override
        protected @NotNull CompletableFuture<Chunk> getChunkAtAsync(@NotNull org.bukkit.Location target) {
            loads++;
            tracedBeforeLoad = trace.stream().anyMatch(line -> line.contains("chunk=(-1,-2)")
                    && line.contains("stage=chunk-load") && line.contains("event=start"));
            return load;
        }

        @Override
        public void log(@NotNull Level level, @NotNull String message, @NotNull Throwable... exceptions) {
            if (message.startsWith("[RTP]")) trace.add(message);
            else super.log(level, message, exceptions);
        }
    }
}
