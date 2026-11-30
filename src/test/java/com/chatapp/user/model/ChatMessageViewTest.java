package com.chatapp.user.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import com.chatapp.user.model.ChatMessageView.DeliveryState;

import org.junit.jupiter.api.Test;

class ChatMessageViewTest {

    @Test
    void constructorSuppliesSafeDefaults() {
        ChatMessageView view = new ChatMessageView(
            null, null, 1L, 2L, null, null, null
        );

        assertEquals("", view.text());
        assertEquals(Instant.EPOCH, view.createdAt());
        assertEquals(DeliveryState.PENDING, view.state());
    }

    @Test
    void sameMessageMatchesClientIdOrServerIdButNeverTwoEmptyIds() {
        ChatMessageView source = new ChatMessageView(
            8L, "client-8", 1L, 2L, "hello", Instant.EPOCH, DeliveryState.SENT
        );

        assertFalse(source.sameMessage(null));
        assertTrue(source.sameMessage(new ChatMessageView(
            null, "client-8", 1L, 2L, "hello", Instant.EPOCH, DeliveryState.PENDING
        )));
        assertTrue(source.sameMessage(new ChatMessageView(
            8L, "other-client", 1L, 2L, "hello", Instant.EPOCH, DeliveryState.SENT
        )));
        assertFalse(source.sameMessage(new ChatMessageView(
            9L, "other-client", 1L, 2L, "hello", Instant.EPOCH, DeliveryState.SENT
        )));
        assertFalse(new ChatMessageView(
            null, null, 1L, 2L, "one", Instant.EPOCH, DeliveryState.PENDING
        ).sameMessage(new ChatMessageView(
            null, null, 1L, 2L, "two", Instant.EPOCH, DeliveryState.PENDING
        )));
    }

    @Test
    void withStatePreservesIdentityAndAcknowledgedUsesServerData() {
        ChatMessageView pending = new ChatMessageView(
            null, "client-1", 1L, 2L, "hello", Instant.ofEpochSecond(1), DeliveryState.PENDING
        );
        Instant serverTime = Instant.ofEpochSecond(9);

        ChatMessageView failed = pending.withState(DeliveryState.FAILED);
        assertEquals(DeliveryState.FAILED, failed.state());
        assertNull(failed.messageId());
        assertEquals("client-1", failed.clientMessageId());
        assertEquals("hello", failed.text());

        ChatMessageView sent = pending.acknowledged(31L, serverTime);
        assertEquals(31L, sent.messageId());
        assertEquals("client-1", sent.clientMessageId());
        assertEquals(serverTime, sent.createdAt());
        assertEquals(DeliveryState.SENT, sent.state());

        ChatMessageView sentWithoutServerTime = pending.acknowledged(32L, null);
        assertEquals(Instant.ofEpochSecond(1), sentWithoutServerTime.createdAt());
    }

    @Test
    void normalizeHandlesNullBlankOversizedAndValidInput() {
        assertEquals("", ChatMessageView.normalize(null, 5));
        assertEquals("", ChatMessageView.normalize("   ", 5));
        assertEquals("abcde", ChatMessageView.normalize("   abcdefgh   ", 5));
        assertEquals("hello", ChatMessageView.normalize("  hello  ", 5));
    }
}
