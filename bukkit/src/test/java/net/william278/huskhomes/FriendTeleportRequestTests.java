package net.william278.huskhomes;

import be.seeseemelk.mockbukkit.MockBukkit;
import com.google.gson.GsonBuilder;
import net.william278.huskhomes.command.TpRequestCommand;
import net.william278.huskhomes.event.*;
import net.william278.huskhomes.manager.Manager;
import net.william278.huskhomes.manager.RequestsManager;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.teleport.TeleportRequest;
import net.william278.huskhomes.teleport.TimedTeleport;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.user.SavedUser;
import net.william278.huskhomes.util.TransactionResolver;
import net.william278.huskhomes.util.Task;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FriendTeleportRequestTests {
    HuskHomes plugin;
    OnlineUser sender, recipient;
    RequestsManager requests;
    CompletableFuture<Boolean> decision;
    ReceiveTeleportRequestEvent received;
    Queue<Runnable> async = new ConcurrentLinkedQueue<>();

    @BeforeEach
    void setup() {
        MockBukkit.mock();
        var platform = MockBukkit.load(BukkitHuskHomes.class);
        plugin = mock(HuskHomes.class);
        when(plugin.getPlugin()).thenReturn(plugin);
        when(plugin.getSettings()).thenReturn(platform.getSettings());
        when(plugin.getLocales()).thenReturn(platform.getLocales());
        sender = user("Alice");
        recipient = user("Bob");
        when(plugin.getOnlineUserExact("Alice")).thenReturn(Optional.of(sender));
        when(plugin.getOnlineUserExact("Bob")).thenReturn(Optional.of(recipient));
        when(plugin.getOnlineUser("Bob")).thenReturn(Optional.of(recipient));
        when(plugin.runSync(any())).thenAnswer(c -> { ((Runnable)c.getArgument(0)).run(); return null; });
        when(plugin.runAsync(any())).thenAnswer(c -> { async.add(c.getArgument(0)); return null; });
        doCallRealMethod().when(plugin).fireEvent(any(), any());
        decision = new CompletableFuture<>();
        when(plugin.getReceiveTeleportRequestEvent(any(), any())).thenAnswer(c -> {
            received = new ReceiveTeleportRequestEvent(c.getArgument(0), c.getArgument(1));
            received.setAutoAcceptDecision(decision);
            return received;
        });
        when(plugin.getSendTeleportRequestEvent(any(), any())).thenReturn(mock(ISendTeleportRequestEvent.class));
        when(plugin.getReplyTeleportRequestEvent(any(), any())).thenReturn(mock(IReplyTeleportRequestEvent.class));
        requests = spy(new RequestsManager(plugin));
        // Most tests isolate authorization and queue behavior from the actual transport.
        doNothing().when(requests).handleLocalRequestResponse(any(), any());
        var manager = mock(Manager.class);
        when(manager.requests()).thenReturn(requests);
        when(plugin.getManager()).thenReturn(manager);
        when(plugin.validateTransaction(any(), any())).thenReturn(true);
    }

    OnlineUser user(String name) {
        var user = mock(OnlineUser.class);
        when(user.getName()).thenReturn(name);
        when(user.getUuid()).thenReturn(UUID.randomUUID());
        when(user.getPosition()).thenReturn(Position.at(0, 64, 0, World.from("world"), "survival"));
        return user;
    }

    TeleportRequest request(TeleportRequest.Type type) {
        return new TeleportRequest(sender, type, Instant.now().getEpochSecond() + 60);
    }

    void drain() {
        Runnable next;
        while ((next = async.poll()) != null) next.run();
    }

    @AfterEach
    void close() {
        decision.complete(false);
        MockBukkit.unmock();
    }

    @Test
    void ordinaryTpaCommandAutoAcceptsOnlyAfterDecisionAndOriginalSendCharge() {
        new TpRequestCommand(plugin, TeleportRequest.Type.TPA) {}.execute(sender, new String[]{"Bob"});
        drain();
        verify(plugin).performTransaction(sender, TransactionResolver.Action.SEND_TELEPORT_REQUEST);
        verify(requests, never()).handleLocalRequestResponse(any(), any());
        decision.complete(true);
        drain();
        var order = inOrder(plugin, requests);
        order.verify(plugin).performTransaction(sender, TransactionResolver.Action.SEND_TELEPORT_REQUEST);
        order.verify(requests).handleLocalRequestResponse(eq(sender), argThat(r -> r.getStatus() == TeleportRequest.Status.ACCEPTED));
        assertTrue(requests.getLastTeleportRequest(recipient).isEmpty());
    }

    @Test
    void falseDecisionKeepsOrdinaryPendingRequestAndButtons() {
        var request = request(TeleportRequest.Type.TPA);
        requests.sendLocalTeleportRequest(request, recipient);
        decision.complete(false);
        drain();
        assertSame(request, requests.getLastTeleportRequest(recipient).orElseThrow());
        assertEquals(TeleportRequest.Status.PENDING, request.getStatus());
        verify(recipient).sendRichMessage(anyString());
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void failedDecisionFallsBackToOrdinaryRequest() {
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        decision.completeExceptionally(new IllegalStateException("Database unavailable"));
        drain();
        verify(recipient).sendRichMessage(anyString());
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void decisionTimeoutDoesNotAuthorizeLateCompletion() throws Exception {
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        drain();
        assertFalse(decision.get(5, TimeUnit.SECONDS));
        // get() may wake before its dependent callback enqueues the async continuation.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (async.isEmpty() && System.nanoTime() < deadline) Thread.sleep(5);
        drain();
        assertFalse(decision.complete(true));
        verify(recipient).sendRichMessage(anyString());
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void hereAndLegacyRequestsNeverAutomaticallyAccept() {
        var here = request(TeleportRequest.Type.TPA_HERE);
        requests.sendLocalTeleportRequest(here, recipient);
        decision.complete(true);
        drain();
        assertEquals(TeleportRequest.Status.PENDING, here.getStatus());
        requests.removeTeleportRequest("Alice", recipient);
        var legacy = request(TeleportRequest.Type.TPA);
        legacy.setRequesterUuid(null);
        requests.sendLocalTeleportRequest(legacy, recipient);
        drain();
        assertEquals(TeleportRequest.Status.PENDING, legacy.getStatus());
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void cancelledEventNeverQueuesOrAccepts() {
        when(plugin.fireIsCancelled(any())).thenReturn(true);
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        decision.complete(true);
        drain();
        assertTrue(requests.getLastTeleportRequest(recipient).isEmpty());
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void vanishedAndIgnoringRecipientsNeverQueue() {
        when(recipient.isVanished()).thenReturn(true);
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        when(recipient.isVanished()).thenReturn(false);
        var saved = mock(SavedUser.class);
        when(saved.isIgnoringTeleports()).thenReturn(true);
        when(plugin.getSavedUser(recipient)).thenReturn(Optional.of(saved));
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        assertTrue(requests.getLastTeleportRequest(recipient).isEmpty());
        verify(plugin, never()).getReceiveTeleportRequestEvent(any(), any());
    }

    @Test
    void reconnectedRecipientCannotInheritPendingDecision() {
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        drain();
        var reconnected = user("Bob");
        when(plugin.getOnlineUserExact("Bob")).thenReturn(Optional.of(reconnected));
        decision.complete(true);
        drain();
        verify(requests, never()).handleLocalRequestResponse(any(), any());
    }

    @Test
    void manualAndAutomaticAcceptanceConsumeTheRequestOnlyOnce() {
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        drain();
        requests.respondToTeleportRequestBySenderName(recipient, "Alice", true);
        decision.complete(true);
        drain();
        verify(requests, times(1)).handleLocalRequestResponse(eq(sender), any());
    }

    @Test
    void concurrentDuplicateReceiveCallbacksQueueOnlyOneRequest() {
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        drain();
        decision.complete(true);
        drain();
        verify(requests, times(1)).handleLocalRequestResponse(eq(sender), any());
    }

    @Test
    void serializedCrossServerRequestPreservesRequesterUuid() {
        var gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
        var source = request(TeleportRequest.Type.TPA);
        var json = gson.toJsonTree(source).getAsJsonObject();
        assertEquals(sender.getUuid(), gson.fromJson(json, TeleportRequest.class).getRequesterUuid());
        json.remove("requester_uuid");
        assertNull(gson.fromJson(json, TeleportRequest.class).getRequesterUuid());
    }

    @Test
    void autoAcceptanceUsesExistingTimedTeleportAndAcceptanceCost() {
        doCallRealMethod().when(requests).handleLocalRequestResponse(any(), any());
        when(sender.getMaxTeleportWarmup(anyInt())).thenReturn(7);
        when(plugin.validateTransaction(any(), any(), any())).thenReturn(true);
        when(plugin.getTeleportWarmupEvent(any(), anyInt())).thenReturn(mock(ITeleportWarmupEvent.class));
        when(plugin.getCurrentlyOnWarmup()).thenReturn(ConcurrentHashMap.newKeySet());
        when(plugin.getWarmupDamagedUsers()).thenReturn(ConcurrentHashMap.newKeySet());
        when(plugin.getRepeatingTask(any(), eq(sender), eq(20L))).thenReturn(mock(Task.Repeating.class));
        requests.sendLocalTeleportRequest(request(TeleportRequest.Type.TPA), recipient);
        decision.complete(true);
        drain();
        verify(sender).getMaxTeleportWarmup(plugin.getSettings().getGeneral().getTeleportWarmupTime());
        verify(plugin).validateTransaction(sender, TransactionResolver.Action.ACCEPT_TELEPORT_REQUEST, null);
        verify(plugin).getTeleportWarmupEvent(argThat(t -> t.getActions().contains(TransactionResolver.Action.ACCEPT_TELEPORT_REQUEST)), eq(7));
        verify(sender, never()).teleportLocally(any(), anyBoolean());
    }

    @Test
    void warmupReadsExistingNumericalPermissions() {
        var user = mock(OnlineUser.class, withSettings().useConstructor(UUID.randomUUID(), "Player", plugin).defaultAnswer(CALLS_REAL_METHODS));
        when(user.getPermissions()).thenReturn(Map.of("huskhomes.teleport_warmup.3", true));
        assertEquals(3, user.getMaxTeleportWarmup(10));
        when(user.getPermissions()).thenReturn(Map.of());
        assertEquals(10, user.getMaxTeleportWarmup(10));
    }

    @Test
    void mismatchedUuidResponseCannotTeleportAnotherPlayerWithSameName() {
        doCallRealMethod().when(requests).handleLocalRequestResponse(any(), any());
        var request = request(TeleportRequest.Type.TPA);
        request.setRequesterUuid(UUID.randomUUID());
        request.setStatus(TeleportRequest.Status.ACCEPTED);
        requests.handleLocalRequestResponse(sender, request);
        verify(sender, never()).getMaxTeleportWarmup(anyInt());
        verify(plugin, never()).validateTransaction(any(), any(), any());
    }
}
