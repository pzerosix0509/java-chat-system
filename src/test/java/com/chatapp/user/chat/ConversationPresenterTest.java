package com.chatapp.user.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.chat.ChatGateway.SendAck;
import com.chatapp.user.chat.ConversationPresenter.Event;
import com.chatapp.user.chat.ConversationPresenter.State;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;
import com.chatapp.user.session.UserSession;

import org.junit.jupiter.api.Test;

class ConversationPresenterTest {

    @Test
    void ackAndEventMergeIntoOneBubbleWithPendingSend() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of(message(7, "old"))));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);

        assertEquals(State.READY, presenter.state());
        assertEquals(1, presenter.messages().size());
        assertEquals(null, gateway.historyCalls.get(0).beforeMessageId());
        assertEquals(ConversationPresenter.PAGE_SIZE, gateway.historyCalls.get(0).limit());

        presenter.send("  hello  ");
        assertEquals(2, presenter.messages().size());
        assertEquals("hello", presenter.messages().get(1).text());
        assertEquals(DeliveryState.PENDING, presenter.messages().get(1).state());

        String clientId = gateway.sendCalls.get(0).clientMessageId();
        gateway.completeSend(new SendAck(12L, clientId, "hello", at(12)), null);

        assertEquals(2, presenter.messages().size(), "ACK must not duplicate the bubble");
        assertEquals(DeliveryState.SENT, presenter.messages().get(1).state());
        assertEquals(12L, presenter.messages().get(1).messageId());

        gateway.push(message(12L, "old event"));
        gateway.push(new ChatMessageView(
            12L, clientId, 42L, 2L, "hello", at(12), DeliveryState.SENT
        ));
        gateway.push(message(13L, "new event"));

        assertEquals(3, presenter.messages().size());
        assertEquals(13L, presenter.messages().get(2).messageId());
    }

    @Test
    void pagingPrependsOlderRowsAndStopsWhenServerReturnsEmptyPage() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of(message(20, "new"))));
        gateway.historyResults.add(Completed(List.of(message(10, "old"))));
        gateway.historyResults.add(Completed(List.of()));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.openConversation(42L);
        assertNull(gateway.historyCalls.get(0).beforeMessageId());

        presenter.loadOlder();
        assertEquals(2, presenter.messages().size());
        assertEquals(10L, presenter.messages().get(0).messageId());
        assertEquals(1, presenter.lastAddedCount());
        assertEquals(20L, gateway.historyCalls.get(1).beforeMessageId());

        presenter.loadOlder();
        assertEquals(2, presenter.messages().size());
        assertEquals(10L, gateway.historyCalls.get(2).beforeMessageId());
        presenter.loadOlder();
        assertEquals(3, gateway.historyCalls.size(), "exhausted history must not be requested again");
    }

    @Test
    void failedSendIsRetriedWithTheSameClientId() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of()));
        gateway.sendResults.add(CompletableFuture.failedFuture(
            new CompletionException(new IllegalStateException("Kết nối đứt"))
        ));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);

        presenter.send("retry me");
        assertEquals(DeliveryState.FAILED, presenter.messages().get(0).state());
        assertEquals("Kết nối đứt", presenter.error());
        String clientId = gateway.sendCalls.get(0).clientMessageId();

        presenter.retry(clientId);
        assertEquals(DeliveryState.PENDING, presenter.messages().get(0).state());
        assertEquals(2, gateway.sendCalls.size());
        assertEquals(clientId, gateway.sendCalls.get(1).clientMessageId());
        gateway.completeSend(new SendAck(30L, clientId, "retry me", at(30)), null);
        assertEquals(DeliveryState.SENT, presenter.messages().get(0).state());
        assertEquals(30L, presenter.messages().get(0).messageId());
        assertEquals(1, presenter.messages().size());
    }

    @Test
    void blankAndOversizedInputAreHandledBeforeSending() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of()));
        List<Event> events = new ArrayList<>();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.addListener((event, message) -> events.add(event));
        presenter.openConversation(42L);

        presenter.send("   ");
        assertTrue(events.contains(Event.ERROR));
        assertTrue(gateway.sendCalls.isEmpty());

        presenter.send("x".repeat(5_000));
        assertTrue(gateway.sendCalls.isEmpty(), "Oversized input must not be silently truncated");
        presenter.send("x".repeat(4000));
        assertEquals(4000, gateway.sendCalls.getFirst().text().length());
    }

    @Test
    void sendWithoutConversationIsRejected() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.send("hello");

        assertEquals(State.ERROR, presenter.state());
        assertNotNull(presenter.error());
        assertTrue(gateway.sendCalls.isEmpty());
    }

    @Test
    void historyFailureIsExposedAsErrorState() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(CompletableFuture.failedFuture(
            new CompletionException(new IllegalStateException("DB lỗi"))
        ));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.openConversation(42L);

        assertEquals(State.ERROR, presenter.state());
        assertEquals("DB lỗi", presenter.error());
        assertTrue(presenter.messages().isEmpty());
    }

    @Test
    void eventsFromAnotherConversationAreIgnored() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of()));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);

        gateway.push(message(99L, "wrong conversation", 7L));

        assertTrue(presenter.messages().isEmpty());
    }

    @Test
    void jumpToMessageLoadsPagesUntilTheMessageIsFound() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of(message(20, "page 1"))));
        gateway.historyResults.add(Completed(List.of(message(10, "target"))));
        gateway.historyResults.add(Completed(List.of()));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);

        assertEquals(0, presenter.jumpToMessage(20).join());
        assertEquals(0, presenter.jumpToMessage(10).join());
        assertEquals(-1, presenter.jumpToMessage(404).join());
        assertEquals(3, gateway.historyCalls.size());
    }

    @Test
    void uiExecutorControlsWhenAsyncResultsAreApplied() {
        FakeGateway gateway = new FakeGateway();
        List<Runnable> queued = new ArrayList<>();
        gateway.historyResults.add(Completed(List.of(message(8, "queued"))));
        ConversationPresenter presenter = new ConversationPresenter(
            gateway, queued::add, () -> 1L
        );

        presenter.openConversation(42L);

        assertEquals(State.LOADING, presenter.state());
        assertTrue(presenter.messages().isEmpty());
        assertEquals(1, queued.size());
        queued.get(0).run();
        assertEquals(State.READY, presenter.state());
        assertEquals(1, presenter.messages().size());
    }

    @Test
    void detachClosesSubscriptionAndClearsCurrentConversation() {
        FakeGateway gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of()));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        assertTrue(gateway.subscriptionCreated);

        presenter.detach();

        assertTrue(gateway.subscriptionClosed);
        assertEquals(State.IDLE, presenter.state());
        assertEquals(0L, presenter.conversationId());
        gateway.push(message(50, "after logout"));
        assertTrue(presenter.messages().isEmpty());
    }

    @Test
    void subscriptionFailureMovesPresenterToError() {
        FakeGateway gateway = new FakeGateway();
        gateway.failOnSubscribe = true;
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.openConversation(42L);

        assertEquals(State.ERROR, presenter.state());
        assertTrue(gateway.historyCalls.isEmpty());
    }

    @Test
    void synchronousAndNullGatewayResultsDoNotCrashThePresenter() {
        FakeGateway gateway = new FakeGateway();
        gateway.throwOnSend = true;
        gateway.throwOnHistory = true;
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.openConversation(42L);
        assertEquals(State.ERROR, presenter.state());
        presenter.send("hello");
        assertEquals(DeliveryState.FAILED, presenter.messages().get(0).state());

        gateway.throwOnHistory = false;
        gateway.nullHistory = true;
        presenter.openConversation(42L);
        assertEquals(State.ERROR, presenter.state());
        assertNotNull(presenter.error());

        gateway.nullHistory = false;
        gateway.nullSend = true;
        presenter.openConversation(42L);
        presenter.send("hello again");
        assertEquals(DeliveryState.FAILED, presenter.messages().get(0).state());
    }

    @Test
    void listenerCanBeRemoved() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        List<Event> events = new ArrayList<>();
        ConversationPresenter.Listener listener = (event, message) -> events.add(event);
        presenter.addListener(listener);
        assertTrue(presenter.removeListener(listener));

        presenter.openConversation(42L);

        assertTrue(events.isEmpty());
    }

    @Test
    void defaultConstructorUsesSessionUserForNewMessages() {
        UserSession.instance().set(new AuthResult("token", 77L, "hieu", "Hieu", "USER"));
        try {
            FakeGateway gateway = new FakeGateway();
            ConversationPresenter presenter = new ConversationPresenter(gateway);

            presenter.openConversation(42L);
            presenter.send("hello");

            assertEquals(77L, presenter.messages().get(0).senderId());
        } finally {
            UserSession.instance().clear();
        }
    }

    @Test
    void retryIgnoresUnknownAndAlreadySentMessages() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        presenter.send("one");
        String clientId = gateway.sendCalls.get(0).clientMessageId();
        gateway.completeSend(new SendAck(9L, clientId, "one", at(9)), null);

        presenter.retry(clientId);
        presenter.retry("missing");

        assertEquals(1, gateway.sendCalls.size());
        assertEquals(DeliveryState.SENT, presenter.messages().get(0).state());
    }

    @Test
    void loadOlderIgnoresRequestsWithoutConversationOrWhilePageIsInFlight() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.loadOlder();
        assertEquals(0, gateway.historyCalls.size());

        CompletableFuture<List<ChatMessageView>> pendingPage = new CompletableFuture<>();
        gateway.historyResults.add(pendingPage);
        presenter.openConversation(42L);
        assertEquals(State.LOADING, presenter.state());

        presenter.loadOlder();
        assertEquals(1, gateway.historyCalls.size(), "only one page may be in flight");

        pendingPage.complete(List.of(message(20, "loaded")));
        assertEquals(State.READY, presenter.state());
        assertEquals(1, presenter.messages().size());
    }

    @Test
    void jumpToMessageReusesInflightFutureAndStopsWhenExhausted() {
        FakeGateway gateway = new FakeGateway();
        CompletableFuture<List<ChatMessageView>> pendingPage = new CompletableFuture<>();
        gateway.historyResults.add(pendingPage);
        gateway.historyResults.add(Completed(List.of()));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);

        CompletableFuture<Integer> first = presenter.jumpToMessage(10L);
        CompletableFuture<Integer> second = presenter.jumpToMessage(11L);
        assertSame(first, second);
        assertEquals(1, gateway.historyCalls.size());

        pendingPage.complete(List.of(message(20, "first page")));
        assertEquals(-1, first.join());
        assertEquals(2, gateway.historyCalls.size());

        assertEquals(-1, presenter.jumpToMessage(12L).join());
        assertEquals(2, gateway.historyCalls.size(), "exhausted history must not be requested again");
    }

    @Test
    void detachCompletesOutstandingJumpWhenSubscriptionCloseFails() {
        FakeGateway gateway = new FakeGateway();
        gateway.failOnSubscriptionClose = true;
        gateway.historyResults.add(new CompletableFuture<>());
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        CompletableFuture<Integer> jump = presenter.jumpToMessage(99L);

        presenter.detach();

        assertEquals(-1, jump.join());
        assertTrue(gateway.subscriptionClosed);
        assertEquals(State.IDLE, presenter.state());
    }

    @Test
    void lateAckAfterConversationSwitchCannotLeakIntoAnotherConversation() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        presenter.send("late");
        String clientId = gateway.sendCalls.get(0).clientMessageId();

        presenter.openConversation(7L);
        gateway.completeSend(new SendAck(55L, clientId, "late", at(55)), null);

        assertTrue(presenter.messages().isEmpty());
    }

    @Test
    void eventsWithSameTimestampOrderNullServerIdFirstAndReplacePending() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        presenter.send("pending");
        String clientId = gateway.sendCalls.get(0).clientMessageId();

        gateway.push(new ChatMessageView(
            null, clientId, 42L, 1L, "pending", at(4), DeliveryState.SENT
        ));
        assertEquals(DeliveryState.PENDING, presenter.messages().get(0).state());

        gateway.push(new ChatMessageView(
            8L, clientId, 42L, 1L, "pending", at(8), DeliveryState.SENT
        ));
        assertEquals(DeliveryState.SENT, presenter.messages().get(0).state());
        assertEquals(8L, presenter.messages().get(0).messageId());

        gateway.push(new ChatMessageView(
            null, "event-a", 42L, 2L, "a", at(5), DeliveryState.SENT
        ));
        gateway.push(new ChatMessageView(
            7L, "event-b", 42L, 2L, "b", at(5), DeliveryState.SENT
        ));

        assertEquals(null, presenter.messages().get(0).messageId());
        assertEquals(7L, presenter.messages().get(1).messageId());
        assertEquals(3, presenter.messages().size());
    }

    @Test
    void historyRowsFromOtherConversationsDuplicatesAndNullPageAreSafe() {
        FakeGateway gateway = new FakeGateway();
        ChatMessageView existing = message(10, "keep");
        gateway.historyResults.add(Completed(List.of(existing)));
        gateway.historyResults.add(Completed(List.of(
            message(9, "wrong conversation", 7L),
            existing,
            new ChatMessageView(0L, null, 42L, 2L, "zero id", at(0), DeliveryState.SENT)
        )));
        gateway.historyResults.add(Completed(null));
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        presenter.openConversation(42L);
        assertEquals(1, presenter.messages().size());

        presenter.loadOlder();
        assertEquals(2, presenter.messages().size());
        assertEquals(0L, presenter.messages().get(0).messageId());

        presenter.loadOlder();
        assertEquals(2, presenter.messages().size());
        assertEquals(0, presenter.lastAddedCount());
    }

    @Test
    void failuresWithoutMessageUseFallbackText() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);

        gateway.historyResults.add(CompletableFuture.failedFuture(new IllegalStateException()));
        presenter.openConversation(42L);
        assertEquals("Có lỗi khi gửi/tải tin nhắn.", presenter.error());

        gateway.historyResults.add(CompletableFuture.failedFuture(new IllegalStateException("  ")));
        presenter.openConversation(42L);
        assertEquals("Có lỗi khi gửi/tải tin nhắn.", presenter.error());
    }

    @Test
    void nullAckMarksPendingSendFailed() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        presenter.send("no ack");

        gateway.completeSend(null, null);

        assertEquals(DeliveryState.FAILED, presenter.messages().get(0).state());
        assertEquals("Server không trả về kết quả gửi tin.", presenter.error());
    }

    private static Instant at(long epochSecond) {
        return Instant.ofEpochSecond(epochSecond);
    }

    private static ChatMessageView message(long messageId, String text) {
        return message(messageId, text, 42L);
    }

    private static ChatMessageView message(long messageId, String text, long conversationId) {
        return new ChatMessageView(
            messageId, null, conversationId, 2L, text, at(messageId), DeliveryState.SENT
        );
    }

    private static <T> CompletableFuture<T> Completed(T value) {
        return CompletableFuture.completedFuture(value);
    }

    private record SendCall(String clientMessageId, long conversationId, String text) {
    }

    private record HistoryCall(long conversationId, Long beforeMessageId, int limit) {
    }

    @Test void reconnectRecoversAllPagesAndDeduplicatesLiveEvents() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway, Runnable::run, () -> 1L);
        presenter.openConversation(42L);
        var first = java.util.stream.LongStream.rangeClosed(1,100).mapToObj(id -> message(id,"offline")).toList();
        gateway.syncResults.add(Completed(first));
        gateway.syncResults.add(Completed(List.of(message(101,"last"))));
        gateway.push(message(101,"live raced catch-up"));
        gateway.reconnect.run();
        assertEquals(101,presenter.messages().size());
        assertEquals(List.of(0L,100L,101L),gateway.syncCursors);
        assertEquals(1L,presenter.messages().getFirst().messageId());
        gateway.syncResults.add(CompletableFuture.failedFuture(new IllegalStateException("lost")));
        gateway.reconnect.run();
        assertEquals(State.ERROR,presenter.state());
        presenter.detach();
        gateway.reconnect.run();
        assertTrue(presenter.messages().isEmpty());
    }

    @Test void delayedHistoryCannotReplaceNewConversationAndCursorUsesTimeThenId() {
        FakeGateway gateway = new FakeGateway();
        var pending = new CompletableFuture<List<ChatMessageView>>();
        gateway.historyResults.add(pending);
        ConversationPresenter presenter = new ConversationPresenter(gateway,Runnable::run,()->1L);
        presenter.openConversation(7);
        gateway.historyResults.add(Completed(List.of(
            new ChatMessageView(90L,"a",42,2,"earlier",at(1),DeliveryState.SENT),
            new ChatMessageView(10L,"b",42,2,"later",at(2),DeliveryState.SENT))));
        presenter.openConversation(42);
        pending.complete(List.of(message(999,"stale",7)));
        presenter.loadOlder();
        assertEquals(90L,gateway.historyCalls.getLast().beforeMessageId());
        assertEquals(2,presenter.messages().size());
    }

    @Test void differentSendersMayReuseClientKeyAndHistoryConfirmsFailedSend() {
        FakeGateway gateway = new FakeGateway();
        ConversationPresenter presenter = new ConversationPresenter(gateway,Runnable::run,()->1L);
        presenter.openConversation(42);
        presenter.send("hello");
        String key=gateway.sendCalls.getFirst().clientMessageId();
        gateway.push(new ChatMessageView(1L,key,42,2,"other",at(1),DeliveryState.SENT));
        assertEquals(2,presenter.messages().size());
        gateway.push(new ChatMessageView(2L,key,42,1,"hello",at(2),DeliveryState.SENT));
        gateway.completeSend(null,new IllegalStateException("ack lost"));
        assertTrue(presenter.messages().stream().allMatch(row->row.state()==DeliveryState.SENT));
    }

    private static final class FakeGateway implements ChatGateway {
        private Runnable reconnect = () -> {};
        private final Deque<CompletableFuture<List<ChatMessageView>>> syncResults = new ArrayDeque<>();
        private final List<Long> syncCursors = new ArrayList<>();
        @Override public AutoCloseable onReconnect(Runnable listener) { reconnect=listener; return () -> {}; }
        @Override public CompletableFuture<List<ChatMessageView>> sync(long id,Long after,int limit) {
            syncCursors.add(after==null ? 0L : after);
            return syncResults.isEmpty() ? Completed(List.of()) : syncResults.remove();
        }
        private final Deque<CompletableFuture<SendAck>> sendResults = new ArrayDeque<>();
        private final Map<String, CompletableFuture<SendAck>> pendingSends = new LinkedHashMap<>();
        private final Deque<CompletableFuture<List<ChatMessageView>>> historyResults = new ArrayDeque<>();
        private final List<SendCall> sendCalls = new ArrayList<>();
        private final List<HistoryCall> historyCalls = new ArrayList<>();
        private final List<Consumer<ChatMessageView>> listeners = new ArrayList<>();
        private boolean subscriptionCreated;
        private boolean subscriptionClosed;
        private boolean failOnSubscribe;
        private boolean failOnSubscriptionClose;
        private boolean throwOnSend;
        private boolean throwOnHistory;
        private boolean nullSend;
        private boolean nullHistory;

        @Override
        public CompletableFuture<SendAck> send(
            String clientMessageId, long conversationId, String text
        ) {
            SendCall call = new SendCall(clientMessageId, conversationId, text);
            sendCalls.add(call);
            if (throwOnSend) {
                throw new IllegalStateException("socket bug");
            }
            if (nullSend) {
                return null;
            }
            CompletableFuture<SendAck> queued = sendResults.poll();
            if (queued != null) {
                return queued;
            }
            CompletableFuture<SendAck> pending = new CompletableFuture<>();
            pendingSends.put(clientMessageId, pending);
            return pending;
        }

        void completeSend(SendAck ack, Throwable failure) {
            CompletableFuture<SendAck> queued = sendResults.poll();
            CompletableFuture<SendAck> pending = queued == null
                ? pendingSends.values().stream().findFirst().orElse(null)
                : queued;
            if (pending == null) {
                throw new IllegalStateException("No pending send to complete");
            }
            if (failure == null) {
                pending.complete(ack);
            } else {
                pending.completeExceptionally(failure);
            }
            pendingSends.values().remove(pending);
        }

        @Override
        public CompletableFuture<List<ChatMessageView>> history(
            long conversationId, Long beforeMessageId, int limit
        ) {
            historyCalls.add(new HistoryCall(conversationId, beforeMessageId, limit));
            if (throwOnHistory) {
                throw new IllegalStateException("socket bug");
            }
            if (nullHistory) {
                return null;
            }
            CompletableFuture<List<ChatMessageView>> queued = historyResults.poll();
            return queued == null ? Completed(List.of()) : queued;
        }

        @Override
        public AutoCloseable onMessage(Consumer<ChatMessageView> listener) {
            if (failOnSubscribe) {
                throw new IllegalStateException("listener bug");
            }
            subscriptionCreated = true;
            listeners.add(listener);
            return () -> {
                subscriptionClosed = true;
                listeners.remove(listener);
                if (failOnSubscriptionClose) {
                    throw new IllegalStateException("close bug");
                }
            };
        }

        void push(ChatMessageView message) {
            listeners.forEach(listener -> listener.accept(message));
        }
    }

    @Test void jumpFailureCompletesAndCanBeRetried() {
        var gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of(message(20,"new"))));
        gateway.historyResults.add(CompletableFuture.failedFuture(new IllegalStateException("offline")));
        var presenter = new ConversationPresenter(gateway,Runnable::run,()->1L);
        presenter.openConversation(42);
        assertTrue(presenter.jumpToMessage(1).isCompletedExceptionally());
        gateway.historyResults.add(Completed(List.of(message(1,"target"))));
        assertEquals(0,presenter.jumpToMessage(1).join());
        assertEquals(1,presenter.messages().getFirst().messageId());
    }

    @Test void switchingConversationDiscardsPendingJumpAndLateHistory() {
        var gateway = new FakeGateway();
        gateway.historyResults.add(Completed(List.of(message(20,"new"))));
        var delayed = new CompletableFuture<List<ChatMessageView>>();
        gateway.historyResults.add(delayed);
        var presenter = new ConversationPresenter(gateway,Runnable::run,()->1L);
        presenter.openConversation(42);
        var jump=presenter.jumpToMessage(1);
        presenter.openConversation(99);
        delayed.complete(List.of(message(1,"private")));
        assertEquals(-1,jump.join());
        assertTrue(presenter.messages().isEmpty());
        assertEquals(99,presenter.conversationId());
    }

}
