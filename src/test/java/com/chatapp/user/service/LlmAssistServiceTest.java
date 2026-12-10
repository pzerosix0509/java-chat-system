package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.session.UserSession;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

class LlmAssistServiceTest {
    @Test
    void rejectsBlankInput() {
        LlmAssistService service = new LlmAssistService(new UserSession());
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> service.rewrite(" ").get());
        assertTrue(ex.getCause() instanceof AuthFailure);
        assertEquals("VALIDATION", ((AuthFailure) ex.getCause()).code());
    }

    @Test
    void rejectsWhenNoSession() {
        LlmAssistService service = new LlmAssistService(new UserSession());
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> service.suggestReply("hello").get());
        assertTrue(ex.getCause() instanceof AuthFailure);
        assertEquals("INVALID_SESSION", ((AuthFailure) ex.getCause()).code());
    }

    @Test
    void requiresConsentBeforeSendingEncryptedContentAndBoundsInput() {
        var service = new LlmAssistService(new UserSession());
        var mode = LlmAssistService.Mode.SUGGEST_REPLY;
        assertEquals("CONSENT", assertInstanceOf(AuthFailure.class, assertThrows(ExecutionException.class,
                () -> service.assist(mode, "group text", true, false).get()).getCause()).code());
        assertEquals("INVALID_SESSION", assertInstanceOf(AuthFailure.class, assertThrows(ExecutionException.class,
                () -> service.assist(mode, "x".repeat(4000), true, true).get()).getCause()).code());
        assertEquals("VALIDATION", assertInstanceOf(AuthFailure.class, assertThrows(ExecutionException.class,
                () -> service.assist(mode, "x".repeat(4001), true, true).get()).getCause()).code());
    }

    @Test
    void contextContainsOnlyExplicitlySelectedReadableSentMessagesFromThisConversation() {
        var first = row(1, "một", ChatMessageView.DeliveryState.SENT, true);
        var second = row(1, "hai", ChatMessageView.DeliveryState.SENT, true);
        assertEquals("một\nhai", LlmAssistService.selectedContext(1, List.of(first, second)));
        assertEquals("một\nmột\nmột\nmột\nmột", LlmAssistService.selectedContext(1, Collections.nCopies(5, first)));
        assertThrows(AuthFailure.class, () -> LlmAssistService.selectedContext(1, Collections.nCopies(6, first)));
        assertThrows(AuthFailure.class, () -> LlmAssistService.selectedContext(1, List.of()));
        for (var invalid : List.of(row(2, "other", ChatMessageView.DeliveryState.SENT, true),
                row(1, "ciphertext", ChatMessageView.DeliveryState.SENT, false),
                row(1, "pending", ChatMessageView.DeliveryState.PENDING, true),
                row(1, " ", ChatMessageView.DeliveryState.SENT, true))) {
            assertThrows(AuthFailure.class, () -> LlmAssistService.selectedContext(1, List.of(first, invalid)));
        }
    }

    private static ChatMessageView row(long conversation, String text, ChatMessageView.DeliveryState state, boolean readable) {
        return new ChatMessageView(1L, "fixture", conversation, 1L, text, Instant.EPOCH, state, "", readable);
    }
}
