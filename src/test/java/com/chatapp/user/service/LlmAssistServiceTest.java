package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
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
}
