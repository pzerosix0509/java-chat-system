package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

class ReportSpamServiceTest {
    @Test
    void rejectsBlankUsername() {
        ReportSpamService service = new ReportSpamService(new UserSession());
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> service.reportUser("   ", "SPAM", "details").get());
        assertTrue(ex.getCause() instanceof AuthFailure);
        assertEquals("VALIDATION", ((AuthFailure) ex.getCause()).code());
    }

    @Test
    void rejectsWhenNoSession() {
        ReportSpamService service = new ReportSpamService(new UserSession());
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> service.reportUser("bob", "SPAM", "details").get());
        assertTrue(ex.getCause() instanceof AuthFailure);
        assertEquals("INVALID_SESSION", ((AuthFailure) ex.getCause()).code());
    }
}
