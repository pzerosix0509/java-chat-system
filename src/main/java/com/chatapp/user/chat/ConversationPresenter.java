package com.chatapp.user.chat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;
import com.chatapp.user.session.UserSession;

/**
 * UI-agnostic state for one direct conversation.
 *
 * <p>Pending sends, ACKs, pushed events and paged history are merged by
 * clientMessageId/messageId so one message never produces two bubbles. Async
 * results are applied through {@code uiExecutor}; controllers pass
 * {@code Platform::runLater}, tests use a direct executor.
 */
public final class ConversationPresenter {

    public static final int PAGE_SIZE = 20;
    public static final int MAX_MESSAGE_LENGTH = 4000;

    public enum State { IDLE, LOADING, READY, ERROR }

    public enum Event { STATE, MESSAGES, HISTORY, ERROR }

    @FunctionalInterface
    public interface Listener {
        void onEvent(Event event, String message);
    }

    private static final Comparator<ChatMessageView> ORDER =
        Comparator.comparing(ChatMessageView::createdAt)
            .thenComparing(view -> view.messageId() == null ? 0L : view.messageId());

    private final ChatGateway gateway;
    private final Consumer<Runnable> uiExecutor;
    private final LongSupplier currentUserId;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<ChatMessageView> messages = new CopyOnWriteArrayList<>();

    private volatile State state = State.IDLE;
    private volatile String error;
    private volatile long conversationId;
    private volatile Long cursor;
    private volatile boolean exhausted;
    private volatile boolean loadingPage;
    private volatile AutoCloseable subscription;
    private volatile int lastAddedCount;
    private long generation;
    private AutoCloseable reconnectSubscription;
    private Long pendingJump;
    private CompletableFuture<Integer> jumpFuture;

    public ConversationPresenter(ChatGateway gateway) {
        this(
            gateway,
            Runnable::run,
            () -> UserSession.instance().current().map(auth -> auth.userId()).orElse(0L)
        );
    }

    public ConversationPresenter(
        ChatGateway gateway,
        Consumer<Runnable> uiExecutor,
        LongSupplier currentUserId
    ) {
        this.gateway = gateway;
        this.uiExecutor = uiExecutor;
        this.currentUserId = currentUserId;
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public boolean removeListener(Listener listener) {
        return listeners.remove(listener);
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    public long conversationId() {
        return conversationId;
    }

    /** Snapshot; callers must not mutate the returned list. */
    public List<ChatMessageView> messages() {
        return List.copyOf(messages);
    }

    /** Number of rows added by the most recent history page, for scroll anchoring. */
    public int lastAddedCount() {
        return lastAddedCount;
    }

    /** Opens a conversation, replacing any previous subscription and page state. */
    public void openConversation(long nextConversationId) {
        detach();
        conversationId = nextConversationId;
        setState(State.LOADING, null);
        try {
            long opened = generation;
            subscription = gateway.onMessage(message -> uiExecutor.accept(() -> {
                if (opened == generation) acceptRemote(message);
            }));
            reconnectSubscription = gateway.onReconnect(() -> uiExecutor.accept(() -> syncPage(null, opened)));
        } catch (RuntimeException failure) {
            fail(failure);
            return;
        }
        loadOlder();
    }

    /** Sends one composer value; blank input and inputs over the limit are rejected. */
    public void send(String rawText) {
        if (rawText != null && rawText.strip().length() > MAX_MESSAGE_LENGTH) {
            error = "Tin nhắn tối đa 4000 ký tự.";
            publish(Event.ERROR, error);
            return;
        }
        String text = ChatMessageView.normalize(rawText, MAX_MESSAGE_LENGTH);
        if (text.isEmpty()) {
            error = "Nhập nội dung tin nhắn trước khi gửi.";
            publish(Event.ERROR, error);
            return;
        }
        if (conversationId <= 0) {
            fail(new IllegalStateException("Chưa mở hội thoại."));
            return;
        }
        ChatMessageView pending = new ChatMessageView(
            null,
            UUID.randomUUID().toString(),
            conversationId,
            currentUserId.getAsLong(),
            text,
            Instant.now(),
            DeliveryState.PENDING
        );
        messages.add(pending);
        publish(Event.MESSAGES, null);
        submitSend(pending);
    }

    /** Retries a failed send with the original clientMessageId. */
    public void retry(String clientMessageId) {
        ChatMessageView failed = findByClientId(clientMessageId);
        if (failed == null || failed.state() != DeliveryState.FAILED) {
            return;
        }
        ChatMessageView retrying = failed.withState(DeliveryState.PENDING);
        replace(failed, retrying);
        publish(Event.MESSAGES, null);
        submitSend(retrying);
    }

    /** Loads the next older page. Callers can ignore this while a page is in flight. */
    public void loadOlder() {
        if (conversationId <= 0 || exhausted || loadingPage) {
            return;
        }
        loadingPage = true;
        CompletableFuture<List<ChatMessageView>> future;
        try {
            future = gateway.history(conversationId, cursor, PAGE_SIZE);
        } catch (RuntimeException failure) {
            loadingPage = false;
            fail(failure);
            return;
        }
        if (future == null) {
            loadingPage = false;
            fail(new IllegalStateException("Server không trả về lịch sử."));
            return;
        }
        long requested = generation;
        future.whenComplete((page, failure) -> uiExecutor.accept(() -> {
            if (requested == generation) completePage(page, failure);
        }));
    }

    /**
     * Returns the index of a message, loading older pages when necessary.
     * Completes with -1 when the message is not in this conversation.
     */
    public CompletableFuture<Integer> jumpToMessage(long messageId) {
        int index = indexOfMessageId(messageId);
        if (index >= 0) {
            return CompletableFuture.completedFuture(index);
        }
        if (exhausted) {
            return CompletableFuture.completedFuture(-1);
        }
        if (jumpFuture != null && !jumpFuture.isDone()) {
            return jumpFuture;
        }
        CompletableFuture<Integer> result = new CompletableFuture<>();
        jumpFuture = result;
        pendingJump = messageId;
        loadOlder();
        return result;
    }

    /** Detaches the event subscription and clears the current conversation. */
    public void detach() {
        generation++;
        if (reconnectSubscription != null) {
            try { reconnectSubscription.close(); } catch (Exception ignored) { }
            reconnectSubscription = null;
        }
        AutoCloseable oldSubscription = subscription;
        subscription = null;
        if (oldSubscription != null) {
            try {
                oldSubscription.close();
            } catch (Exception ignored) {
                // Detach must never prevent switching accounts.
            }
        }
        messages.clear();
        conversationId = 0;
        cursor = null;
        exhausted = false;
        loadingPage = false;
        lastAddedCount = 0;
        pendingJump = null;
        if (jumpFuture != null && !jumpFuture.isDone()) {
            jumpFuture.complete(-1);
        }
        jumpFuture = null;
        error = null;
        state = State.IDLE;
        publish(Event.STATE, null);
    }

    private void syncPage(Long after, long opened) {
        if (opened != generation || conversationId <= 0) return;
        gateway.sync(conversationId, after, 100).whenComplete((page, failure) -> uiExecutor.accept(() -> {
            if (opened != generation) return;
            if (failure != null) { fail(failure); return; }
            page.forEach(this::acceptRemote);
            if (!page.isEmpty()) syncPage(page.getLast().messageId(), opened);
            else setState(State.READY, null);
        }));
    }

    private void submitSend(ChatMessageView message) {
        long requested = generation;
        CompletableFuture<ChatGateway.SendAck> future;
        try {
            future = gateway.send(
                message.clientMessageId(), message.conversationId(), message.text()
            );
        } catch (RuntimeException failure) {
            uiExecutor.accept(() -> { if (requested == generation) completeSend(message.clientMessageId(), null, failure); });
            return;
        }
        if (future == null) {
            uiExecutor.accept(() -> { if (requested == generation) completeSend(message.clientMessageId(), null,
                new IllegalStateException("Server không trả về kết quả gửi tin.")); });
            return;
        }
        future.whenComplete((ack, failure) ->
            uiExecutor.accept(() -> { if (requested == generation) completeSend(message.clientMessageId(), ack, failure); })
        );
    }

    private void completeSend(String clientMessageId, ChatGateway.SendAck ack, Throwable failure) {
        ChatMessageView existing = findByClientId(clientMessageId);
        if (failure != null || ack == null) {
            String message = failure == null
                ? "Server không trả về kết quả gửi tin." : messageOf(failure);
            if (existing != null && existing.state() != DeliveryState.SENT) {
                replace(existing, existing.withState(DeliveryState.FAILED));
            }
            error = message;
            publish(Event.ERROR, message);
            return;
        }
        ChatMessageView sent = ack.toMessage(
            conversationId,
            existing == null ? currentUserId.getAsLong() : existing.senderId()
        );
        if (existing == null) {
            messages.add(sent);
            messages.sort(ORDER);
        } else {
            replace(existing, sent);
        }
        rememberServerId(sent.messageId());
        lastAddedCount = existing == null ? 1 : 0;
        publish(Event.MESSAGES, null);
    }

    private void acceptRemote(ChatMessageView incoming) {
        if (conversationId <= 0 || incoming.conversationId() != conversationId) {
            return;
        }
        int index = indexOfSame(incoming);
        if (index >= 0) {
            ChatMessageView old = messages.get(index);
            if (old.state() == DeliveryState.SENT || incoming.messageId() == null) {
                return;
            }
            replace(old, incoming);
        } else {
            messages.add(incoming);
            messages.sort(ORDER);
            lastAddedCount = 1;
        }
        rememberServerId(incoming.messageId());
        publish(Event.MESSAGES, null);
    }

    private void completePage(List<ChatMessageView> page, Throwable failure) {
        loadingPage = false;
        if (failure != null) {
            fail(failure);
            return;
        }
        int added = 0;
        if (page == null || page.isEmpty()) {
            exhausted = true;
        } else {
            for (ChatMessageView candidate : page) {
                if (candidate.conversationId() != conversationId) {
                    continue;
                }
                int existingIndex = indexOfSame(candidate);
                if (existingIndex < 0) {
                    messages.add(candidate);
                    added++;
                } else {
                    messages.set(existingIndex, candidate);
                }
                rememberServerId(candidate.messageId());
            }
            messages.sort(ORDER);
        }
        lastAddedCount = added;
        setState(State.READY, null);
        publish(Event.HISTORY, String.valueOf(added));
        resolveJump();
        if (pendingJump != null && !exhausted && !loadingPage) {
            loadOlder();
        }
    }

    private void resolveJump() {
        if (pendingJump == null || jumpFuture == null) {
            return;
        }
        int index = indexOfMessageId(pendingJump);
        if (index >= 0 || exhausted) {
            jumpFuture.complete(index);
            pendingJump = null;
            jumpFuture = null;
        }
    }

    private void rememberServerId(Long messageId) {
        if (messageId == null || messageId <= 0) {
            return;
        }
        cursor = messages.stream().filter(row -> row.messageId() != null)
                .min(ORDER).map(ChatMessageView::messageId).orElse(null);
    }

    private void fail(Throwable failure) {
        if (jumpFuture != null) {
            jumpFuture.completeExceptionally(failure);
            jumpFuture = null;
            pendingJump = null;
        }
        error = messageOf(failure);
        setState(State.ERROR, error);
    }

    private void setState(State next, String message) {
        state = next;
        error = message;
        publish(Event.STATE, message);
    }

    private void publish(Event event, String message) {
        listeners.forEach(listener -> listener.onEvent(event, message));
    }

    private ChatMessageView findByClientId(String clientMessageId) {
        if (clientMessageId == null) {
            return null;
        }
        return messages.stream()
            .filter(view -> view.senderId() == currentUserId.getAsLong() && clientMessageId.equals(view.clientMessageId()))
            .findFirst()
            .orElse(null);
    }

    private int indexOfMessageId(long messageId) {
        for (int index = 0; index < messages.size(); index++) {
            ChatMessageView view = messages.get(index);
            if (view.messageId() != null && view.messageId() == messageId) {
                return index;
            }
        }
        return -1;
    }

    private int indexOfSame(ChatMessageView candidate) {
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index).sameMessage(candidate)) {
                return index;
            }
        }
        return -1;
    }

    private void replace(ChatMessageView old, ChatMessageView next) {
        int index = messages.indexOf(old);
        if (index >= 0) {
            messages.set(index, next);
        } else {
            messages.add(next);
        }
        messages.sort(ORDER);
    }

    private static String messageOf(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? "Có lỗi khi gửi/tải tin nhắn." : message;
    }
}
