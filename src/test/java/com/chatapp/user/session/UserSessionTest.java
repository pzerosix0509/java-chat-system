package com.chatapp.user.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthResult;

import org.junit.jupiter.api.Test;

class UserSessionTest {

    @Test
    void setAndClearPublishCurrentValue() {
        UserSession session = new UserSession();
        List<Optional<AuthResult>> seen = new ArrayList<>();
        Consumer<Optional<AuthResult>> listener = seen::add;
        session.addListener(listener);
        AuthResult result = result("token-1");

        session.set(result);
        session.clear();

        assertEquals(2, seen.size());
        assertEquals("token-1", seen.get(0).orElseThrow().sessionToken());
        assertTrue(seen.get(1).isEmpty());
        assertTrue(session.current().isEmpty());
    }

    @Test
    void removedListenerDoesNotReceiveLaterEvents() {
        UserSession session = new UserSession();
        List<Optional<AuthResult>> seen = new ArrayList<>();
        Consumer<Optional<AuthResult>> listener = seen::add;
        session.addListener(listener);

        assertTrue(session.removeListener(listener));
        assertFalse(session.removeListener(listener));
        session.set(result("token-2"));

        assertTrue(seen.isEmpty());
        assertEquals(0, session.listenerCount());
        assertTrue(session.current().isPresent());
    }

    @Test
    void clearingTwiceStillNotifiesListeners() {
        UserSession session = new UserSession();
        List<Optional<AuthResult>> seen = new ArrayList<>();
        session.addListener(seen::add);

        session.clear();
        session.clear();

        assertEquals(2, seen.size());
    }

    private static AuthResult result(String token) {
        return new AuthResult(token, 7L, "hieu", "Hieu", "USER");
    }
}
