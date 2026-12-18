/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 * Copyright (c) William278 and contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.william278.huskhomes.random;

import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.config.Settings;
import net.william278.huskhomes.network.Broker;
import net.william278.huskhomes.network.Message;
import net.william278.huskhomes.network.Payload;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class QueuedRandomTeleportTests {
    @Test
    void schedulerSubmissionAndCancellationNeverHoldQueueMonitor() throws Exception {
        try (Harness h = new Harness(1)) {
            h.deferRefresh = true;
            h.fill(4);
            assertEquals(1, h.refreshSubmissions);
            h.engine.close();
            assertEquals(1, h.refreshCancellations);
            assertEquals(0, h.generations.get());
        }
    }

    @Test
    void timeoutDoesNotFreeBackgroundSlotWhileGroundCheckIsPending() throws Exception {
        try (Harness h = new Harness(1)) {
            h.engine.close();
            h.engine = new QueuedRandomTeleportEngine(h.plugin, new NormalDistributionEngine(h.plugin), 100);
            h.engine.start();
            final CompletableFuture<Optional<Location>> pending = new CompletableFuture<>();
            h.validator = location -> pending;
            h.fill(1);
            h.warning.get(5, TimeUnit.SECONDS);
            assertFalse(pending.isDone());
            h.fill(100);
            assertEquals(1, h.validations.size());
            pending.complete(Optional.empty());
            assertEquals(1, h.validations.size(), "Late completions must not retry");
            h.validator = location -> CompletableFuture.completedFuture(Optional.of(location));
            h.fill(1);
            assertEquals(1, h.validations.size(), "Back off after timeout");
            h.fill(1);
            assertEquals(2, h.validations.size());
            h.take();
            assertEquals(h.validations.get(1).getX(), h.validations.get(2).getX());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleWorkDrainsAcrossWorldRemovalOrReload(boolean reload) throws Exception {
        try (Harness h = new Harness(1)) {
            h.installNormal();
            final CompletableFuture<Optional<Location>> pending = new CompletableFuture<>();
            h.validator = location -> pending;
            h.fill(1);
            if (reload) {
                h.installNormal();
            } else {
                h.worlds = List.of();
                h.fill(1);
                h.worlds = List.of(h.world);
            }
            h.fill(10);
            assertEquals(1, h.validations.size());
            assertFalse(pending.isDone());
            pending.complete(Optional.of(Location.at(0, 65, 0, h.world)));
            h.validator = location -> CompletableFuture.completedFuture(Optional.of(location));
            h.fill(2);
            assertEquals(2, h.validations.size(), "A late success must not fill the replacement queue");
            assertEquals(h.validations.get(1).getX(), h.take().getX());
        }
    }

    @Test
    void hungRefillDoesNotBlockLocalOrCrossServerSearches() throws Exception {
        try (Harness h = new Harness(1)) {
            h.installNormal();
            final CompletableFuture<Optional<Location>> pending = new CompletableFuture<>();
            h.validator = location -> pending;
            h.fill(1);
            h.validator = location -> CompletableFuture.completedFuture(Optional.of(location));
            assertNotNull(h.take());
            assertTrue(h.engine.getCrossServerPosition(h.world).get(1, TimeUnit.SECONDS).isPresent());
            h.fill(10);
            assertEquals(3, h.validations.size());
            pending.completeExceptionally(new IllegalStateException("load failed"));
            h.fill(2);
            assertEquals(4, h.validations.size());
        }
    }

    @Test
    void rejectedWorldBacksOffWithoutStarvingHealthyWorlds() throws Exception {
        try (Harness h = new Harness(10)) {
            h.worlds = List.of(h.world, World.from("healthy"));
            h.generation = world -> CompletableFuture.completedFuture(world.equals(h.world)
                    ? Optional.empty() : Optional.of(h.position(world, h.generations.get())));
            h.fill(7);
            assertEquals(List.of("world", "healthy", "healthy", "world", "healthy", "healthy", "healthy"),
                    h.generatedWorlds.stream().map(World::getName).toList());
        }
    }

    @Test
    void diagnosticsIdentifySourcesAndFloorNegativeChunkCoordinates() throws Exception {
        try (Harness h = new Harness(2)) {
            h.fill(1);
            h.take();
            assertTrue(h.logs.isEmpty());
            set(h.settings.getRtp(), "diagnostics", true);
            h.generation = world -> CompletableFuture.completedFuture(Optional.of(
                    Position.at(-0.1, 65, -16.01, world, "survival")));
            h.fill(1);
            assertTrue(h.engine.getCrossServerPosition(h.world).join().isPresent());
            assertTrue(h.logs.stream().anyMatch(line -> line.contains("source=CROSS_SERVER mode=recheck")
                    && line.contains("world=world attempt=1 chunk=(-1,-2)") && line.contains("event=success")));
            assertTrue(h.logs.stream().anyMatch(line -> line.contains("source=REFILL")));
            h.take();
            assertTrue(h.logs.stream().anyMatch(line -> line.contains("source=LOCAL mode=generate")));
        }
    }

    @Test
    void foregroundTimeoutFinishesWithoutRetryingLateValidation() throws Exception {
        try (Harness h = new Harness(1)) {
            h.engine.close();
            h.engine = new QueuedRandomTeleportEngine(h.plugin, new NormalDistributionEngine(h.plugin), 100);
            final CompletableFuture<Optional<Location>> pending = new CompletableFuture<>();
            h.validator = location -> pending;
            assertTrue(h.engine.getCrossServerPosition(h.world).get(5, TimeUnit.SECONDS).isEmpty());
            assertFalse(pending.isDone());
            pending.complete(Optional.empty());
            assertEquals(1, h.validations.size());
        }
    }

    @Test
    void fillsWithoutPlayersAndStopsAtCapacity() throws Exception {
        try (Harness h = new Harness(3)) {
            h.fill(10);
            assertEquals(3, h.generations.get());
            for (int i = 1; i <= 3; i++) assertEquals(i * 10d, h.take().getX());
            assertEquals(3, h.generations.get());
            assertEquals(3, h.validations.size());
            assertEquals(40d, h.take().getX());
            h.fill(1);
            assertEquals(5, h.generations.get());
        }
    }

    @Test
    void concurrentRequestsConsumeDistinctEntries() throws Exception {
        try (Harness h = new Harness(32); var executor = Executors.newFixedThreadPool(8)) {
            h.fill(32);
            final List<CompletableFuture<Position>> requests = new ArrayList<>();
            for (int i = 0; i < 32; i++) requests.add(CompletableFuture.supplyAsync(h::take, executor));
            CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new)).get(5, TimeUnit.SECONDS);
            assertEquals(32, requests.stream().map(CompletableFuture::join).map(Location::getX).distinct().count());
            assertEquals(32, h.generations.get());
        }
    }

    @Test
    void unsafeCandidatesAreConsumedAndFallBackToFreshSearch() throws Exception {
        try (Harness h = new Harness(1)) {
            h.fill(1);
            h.validator = location -> CompletableFuture.completedFuture(Optional.empty());
            assertEquals(20d, h.take().getX());
            h.validator = location -> CompletableFuture.completedFuture(Optional.of(location));
            assertEquals(30d, h.take().getX());
            assertEquals(1, h.validations.size());
        }
    }

    @Test
    void validationFailureFallsBackAndExpiredCandidatesAreDiscarded() throws Exception {
        try (Harness h = new Harness(1)) {
            h.fill(1);
            h.validator = location -> CompletableFuture.failedFuture(new IllegalStateException("changed world"));
            assertEquals(20d, h.take().getX());
            h.fill(1);
            set(h.engine, "maxAgeNanos", -1L);
            assertEquals(40d, h.take().getX());
            assertEquals(1, h.validations.size());
        }
    }

    @Test
    void refillLimitsConcurrencyAndDoesNotStarveOtherWorlds() throws Exception {
        try (Harness h = new Harness(2)) {
            final World second = World.from("second");
            h.worlds = List.of(h.world, second);
            final CompletableFuture<Optional<Position>> pending = new CompletableFuture<>();
            h.generation = world -> pending;
            h.fill(10);
            assertEquals(1, h.generations.get());
            pending.complete(Optional.of(h.position(h.world, 10)));
            h.generation = world -> CompletableFuture.completedFuture(Optional.of(h.position(world, 20)));
            h.fill(1);
            assertEquals(2, h.generations.get());
            assertEquals(second, h.generatedWorlds.get(1));
        }
    }

    @Test
    void removesUnloadedWorldsAndSkipsRestrictedWorlds() throws Exception {
        try (Harness h = new Harness(2)) {
            h.worlds = List.of(h.world, World.from("world_the_end"));
            h.fill(1);
            h.worlds = List.of();
            h.fill(1);
            h.worlds = List.of(h.world);
            h.fill(1);
            assertEquals(20d, h.take().getX());
            assertEquals(2, h.generations.get());
            assertTrue(h.engine.getRandomPosition(World.from("world_the_end"), new String[0]).join().isEmpty());
        }
    }

    @Test
    void disabledQueueAndCustomArgumentsUseFreshGeneration() throws Exception {
        try (Harness h = new Harness(2)) {
            h.fill(2);
            assertEquals(30d, h.engine.getRandomPosition(h.world, new String[]{"custom"}).join().orElseThrow().getX());
            assertTrue(h.validations.isEmpty());
            h.engine.close();
            set(h.settings.getRtp().getQueue(), "enabled", false);
            h.install();
            h.fill(2);
            assertEquals(3, h.generations.get());
            assertEquals(40d, h.take().getX());
        }
    }

    @Test
    void closingCancelsRefillAndRevalidationWithoutLateReuse() throws Exception {
        try (Harness h = new Harness(2)) {
            h.fill(1);
            final CompletableFuture<Optional<Position>> generating = new CompletableFuture<>();
            h.generation = world -> generating;
            h.fill(1);
            final CompletableFuture<Optional<Location>> validating = new CompletableFuture<>();
            h.validator = location -> validating;
            final CompletableFuture<Optional<Position>> request = h.engine.getRandomPosition(h.world, new String[0]);
            h.engine.close();
            assertTrue(generating.isCancelled());
            assertTrue(request.isCancelled() || request.join().isEmpty());
            validating.complete(Optional.of(Location.at(10, 65, 10, h.world)));
            h.fill(2);
            assertEquals(2, h.generations.get());
            assertTrue(h.engine.getRandomPosition(h.world, new String[0]).join().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void redisRequestConsumesDestinationQueueWithoutAnyOnlinePlayer(boolean apiPayload) throws Exception {
        try (Harness h = new Harness(2)) {
            h.fill(2);
            final List<Message> replies = new ArrayList<>();
            final Broker destination = new Broker(h.plugin) {
                @Override public void initialize() { }
                @Override protected void send(Message message, OnlineUser sender) { replies.add(message); }
                @Override public void close() { }
            };
            final Message request = Message.builder().type(Message.MessageType.REQUEST_RTP_LOCATION)
                    .target("survival", Message.TargetType.SERVER)
                    .payload(apiPayload ? Payload.world(World.from("world")) : Payload.string("world")).build();
            set(request, "sender", "remote-player");
            set(request, "sourceServer", "lobby");
            destination.handleRtpRequestLocation(request);
            assertEquals(1, replies.size());
            final Message reply = replies.getFirst();
            assertEquals(Message.MessageType.RTP_LOCATION, reply.getType());
            assertEquals("remote-player", reply.getTarget());
            assertEquals("survival", reply.getPayload().getPosition().orElseThrow().getServer());
            assertEquals(10d, reply.getPayload().getPosition().orElseThrow().getX());
            assertEquals(20d, h.take().getX());
            assertEquals(2, h.generations.get());
        }
    }

    @Test
    void failedGenerationRepliesWithFailureAndLaterRefillsRecover() throws Exception {
        try (Harness h = new Harness(1)) {
            h.generation = world -> CompletableFuture.failedFuture(new java.util.concurrent.TimeoutException());
            final List<Message> replies = new ArrayList<>();
            final Broker destination = new Broker(h.plugin) {
                @Override public void initialize() { }
                @Override protected void send(Message message, OnlineUser sender) { replies.add(message); }
                @Override public void close() { }
            };
            final Message request = Message.builder().type(Message.MessageType.REQUEST_RTP_LOCATION)
                    .target("survival", Message.TargetType.SERVER).payload(Payload.string("world")).build();
            set(request, "sender", "remote-player");
            set(request, "sourceServer", "lobby");
            destination.handleRtpRequestLocation(request);
            assertEquals(1, replies.size());
            assertTrue(replies.getFirst().getPayload().getPosition().isEmpty());
            h.fill(1);
            h.generation = world -> CompletableFuture.completedFuture(Optional.of(h.position(world, 50)));
            h.fill(1);
            assertEquals(50d, h.take().getX());
            assertEquals(3, h.generations.get());
        }
    }

    @Test
    void synchronousGenerationFailureReturnsEmptyResult() throws Exception {
        try (Harness h = new Harness(1)) {
            h.generation = world -> { throw new IllegalStateException("scheduler stopped"); };
            assertTrue(h.engine.getRandomPosition(h.world, new String[0]).join().isEmpty());
        }
    }

    @Test
    void normalEngineBoundsRetriesAndStopsAfterClose() throws Exception {
        try (Harness h = new Harness(1)) {
            final NormalDistributionEngine engine = new NormalDistributionEngine(h.plugin);
            engine.maxAttempts = 3;
            h.validator = location -> CompletableFuture.completedFuture(Optional.empty());
            assertTrue(engine.getRandomPosition(h.world, new String[0]).join().isEmpty());
            assertEquals(3, h.validations.size());
            final CompletableFuture<Optional<Location>> pending = new CompletableFuture<>();
            h.validator = location -> pending;
            final var request = engine.getRandomPosition(h.world, new String[0]);
            engine.close();
            assertTrue(request.isCancelled());
            pending.complete(Optional.empty());
            assertEquals(4, h.validations.size());
        }
    }

    private static void set(Object target, String field, Object value) throws Exception {
        final var member = target.getClass().getDeclaredField(field);
        member.setAccessible(true);
        member.set(target, value);
    }

    private static final class Harness implements AutoCloseable {
        final Settings settings;
        final World world = World.from("world");
        final AtomicInteger generations = new AtomicInteger();
        final CompletableFuture<String> warning = new CompletableFuture<>();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final List<Location> validations = new CopyOnWriteArrayList<>();
        final List<World> generatedWorlds = new CopyOnWriteArrayList<>();
        final HuskHomes plugin;
        List<World> worlds = List.of(world);
        Function<World, CompletableFuture<Optional<Position>>> generation = w ->
                CompletableFuture.completedFuture(Optional.of(position(w, generations.get() * 10d)));
        Function<Location, CompletableFuture<Optional<Location>>> validator = location ->
                CompletableFuture.completedFuture(Optional.of(location));
        QueuedRandomTeleportEngine engine;
        Runnable tick = () -> { };
        boolean deferRefresh;
        int refreshSubmissions;
        int refreshCancellations;

        Harness(int size) throws Exception {
            final var constructor = Settings.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            settings = constructor.newInstance();
            set(settings.getRtp().getQueue(), "size", size);
            plugin = (HuskHomes) Proxy.newProxyInstance(HuskHomes.class.getClassLoader(), new Class<?>[]{HuskHomes.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getPlugin" -> proxy;
                        case "getSettings" -> settings;
                        case "getServerName" -> "survival";
                        case "getServerSpawn" -> Optional.empty();
                        case "getWorlds" -> worlds;
                        case "getRandomTeleportEngine" -> engine;
                        case "findSafeGroundLocation" -> {
                            final Location location = (Location) args[0];
                            validations.add(location);
                            yield validator.apply(location);
                        }
                        case "getRepeatingTask" -> new Task.Repeating((HuskHomes) proxy, (Runnable) args[0], 20L) {
                            @Override public void run() {
                                assertFalse(Thread.holdsLock(engine));
                                tick = () -> { if (!cancelled) runnable.run(); };
                            }
                            @Override public void cancel() {
                                assertFalse(Thread.holdsLock(engine));
                                super.cancel();
                            }
                        };
                        case "getSyncTask" -> new Task.Sync((HuskHomes) proxy, (Runnable) args[0], 1L) {
                            @Override public void run() {
                                assertFalse(Thread.holdsLock(engine));
                                refreshSubmissions++;
                                if (!cancelled && !deferRefresh) runnable.run();
                            }
                            @Override public void cancel() {
                                assertFalse(Thread.holdsLock(engine));
                                refreshCancellations++;
                                super.cancel();
                            }
                        };
                        case "getAsyncTask" -> new Task.Async((HuskHomes) proxy, (Runnable) args[0], 0L) {
                            @Override public void run() { if (!cancelled) runnable.run(); }
                        };
                        case "log" -> {
                            logs.add((String) args[1]);
                            if (args[0] == java.util.logging.Level.WARNING) warning.complete((String) args[1]);
                            yield null;
                        }
                        default -> {
                            if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                            throw new UnsupportedOperationException(method.getName());
                        }
                    });
            install();
        }

        void install() {
            engine = new QueuedRandomTeleportEngine(plugin, new RandomTeleportEngine(plugin, "test") {
                @Override public CompletableFuture<Optional<Position>> getRandomPosition(World world, String[] args) {
                    generations.incrementAndGet();
                    generatedWorlds.add(world);
                    return generation.apply(world);
                }
            });
            engine.start();
        }

        void installNormal() {
            engine.close();
            engine = new QueuedRandomTeleportEngine(plugin, new NormalDistributionEngine(plugin));
            engine.start();
        }

        Position position(World world, double x) { return Position.at(x, 65, 10, world, "survival"); }
        Position take() { return engine.getRandomPosition(world, new String[0]).join().orElseThrow(); }
        void fill(int passes) { for (int i = 0; i < passes; i++) tick.run(); }
        @Override public void close() { engine.close(); }
    }
}
