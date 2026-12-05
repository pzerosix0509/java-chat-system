package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class PresenceServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void reportsAnInvalidSessionWithoutOpeningARequest() {
        AuthFailure failure = assertFailure(new PresenceService((HeartbeatTask) null).onlineFriendIds());

        assertEquals("INVALID_SESSION", failure.code());
    }

    @Test
    void parsesVisibleOnlineFriendIds() throws Exception {
        var result = MAPPER.readTree("""
                {"onlineFriends":[
                  {"userId":7,"username":"first"},
                  {"userId":12,"username":"second"}
                ]}
                """);

        assertEquals(Set.of(7L, 12L), PresenceService.parse(result));
    }

    @Test
    void rejectsMalformedPresencePayload() throws Exception {
        var result = MAPPER.readTree("{\"onlineFriends\":[{\"userId\":0,\"username\":\"bad\"}]}" );

        AuthFailure failure = assertThrows(AuthFailure.class, () -> PresenceService.parse(result));

        assertEquals("MALFORMED", failure.code());
    }

    private static AuthFailure assertFailure(java.util.concurrent.CompletableFuture<?> future) {
        CompletionException failure = assertThrows(CompletionException.class, future::join);
        return assertInstanceOf(AuthFailure.class, failure.getCause());
    }
}
