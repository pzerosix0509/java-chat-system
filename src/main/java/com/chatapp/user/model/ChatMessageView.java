package com.chatapp.user.model;

import java.time.Instant;

/**
 * One bubble in a direct-conversation view.
 *
 * <p>{@code messageId} is null while the send is pending or failed. The client
 * id is generated locally and stays the same when the user retries, so an ACK,
 * an event and a history row can be merged into a single bubble.
 */
public record ChatMessageView(
    Long messageId,
    String clientMessageId,
    long conversationId,
    long senderId,
    String text,
    Instant createdAt,
    DeliveryState state
) {

    public enum DeliveryState { PENDING, SENT, FAILED }

    public ChatMessageView {
        text = text == null ? "" : text;
        createdAt = createdAt == null ? Instant.EPOCH : createdAt;
        state = state == null ? DeliveryState.PENDING : state;
    }

    /** Two representations of the same message must never create two bubbles. */
    public boolean sameMessage(ChatMessageView other) {
        if (other == null) {
            return false;
        }
        if (senderId == other.senderId && conversationId == other.conversationId
                && clientMessageId != null && clientMessageId.equals(other.clientMessageId)) {
            return true;
        }
        return messageId != null && messageId.equals(other.messageId);
    }

    public ChatMessageView withState(DeliveryState next) {
        return new ChatMessageView(
            messageId, clientMessageId, conversationId, senderId, text, createdAt, next
        );
    }

    public ChatMessageView acknowledged(long serverMessageId, Instant serverTime) {
        return new ChatMessageView(
            serverMessageId,
            clientMessageId,
            conversationId,
            senderId,
            text,
            serverTime == null ? createdAt : serverTime,
            DeliveryState.SENT
        );
    }

    /** Rejects blank or oversized composer input before any request is sent. */
    public static String normalize(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.strip();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
