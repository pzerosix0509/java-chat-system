package com.chatapp.server;

import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import org.junit.jupiter.api.Test;

class SessionLifecycleTest {
    @Test void deadlineIncludesTheConfiguredBoundary() {
        var clock = Clock.fixed(Instant.parse("2026-12-01T04:00:00Z"), ZoneOffset.UTC);
        var timeout = Duration.ofSeconds(120);
        var lastSeen = clock.instant();
        assertFalse(ServerSessionManager.expired(lastSeen, lastSeen.plus(timeout).minusMillis(1), timeout));
        assertTrue(ServerSessionManager.expired(lastSeen, Clock.offset(clock, timeout).instant(), timeout));
    }

    @Test void anUnboundRouterCannotSupplyAnIdentity() {
        var router = new MessageRouter();
        assertThrows(com.chatapp.common.network.Protocol.Failure.class, () -> router.authenticatedUserId(null));
        router.disconnected(null);
        router.close();
    }
}
