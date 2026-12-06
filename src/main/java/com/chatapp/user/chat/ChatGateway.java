package com.chatapp.user.chat;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;

/**
 * Transport boundary for a direct conversation. Implementations run I/O off
 * the JavaFX thread; the presenter never knows about sockets or JSON.
 */
public interface ChatGateway extends AutoCloseable {

    /** Server acknowledgement for a send carrying the original client id. */
    record SendAck(long messageId, String clientMessageId, String text, Instant createdAt) {

        ChatMessageView toMessage(long conversationId, long senderId) {
            return new ChatMessageView(
                messageId,
                clientMessageId,
                conversationId,
                senderId,
                text,
                createdAt,
                DeliveryState.SENT
            );
        }
    }

    CompletableFuture<SendAck> send(String clientMessageId, long conversationId, String text);

    /** Older messages first, using {@code beforeMessageId} as a keyset cursor. */
    CompletableFuture<List<ChatMessageView>> history(
        long conversationId, Long beforeMessageId, int limit
    );

    /** Forward DB catch-up; production transport implements CHAT_SYNC. */
    default CompletableFuture<List<ChatMessageView>> sync(long conversationId, Long afterMessageId, int limit) {
        return CompletableFuture.completedFuture(List.of());
    }

    default CompletableFuture<Void> hide(long conversation, List<Long> ids) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Hide unavailable"));
    }
    default CompletableFuture<Void> clear(long conversation) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Clear unavailable"));
    }
    default CompletableFuture<List<ChatMessageView>> search(Long conversation, String term, Long before, int limit) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Search unavailable"));
    }

    default AutoCloseable onReconnect(Runnable listener) { return () -> {}; }

    /** Registers a listener for pushed CHAT_MESSAGE events on the current session. */
    AutoCloseable onMessage(Consumer<ChatMessageView> listener);

    @Override
    default void close() {
    }
}
