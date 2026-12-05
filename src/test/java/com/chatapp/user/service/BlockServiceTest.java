package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.CompletionException;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void rejectsInvalidUserIdsBeforeUsingTheTransport() {
        var service = new BlockService((HeartbeatTask) null);

        AuthFailure failure = assertFailure(service.blockUser(0));

        assertEquals("VALIDATION", failure.code());
    }

    @Test
    void reportsAnInvalidSessionWithoutOpeningARequest() {
        var service = new BlockService((HeartbeatTask) null);

        AuthFailure blockFailure = assertFailure(service.blockUser(42));
        AuthFailure listFailure = assertFailure(service.listBlockedUsers());

        assertEquals("INVALID_SESSION", blockFailure.code());
        assertEquals("INVALID_SESSION", listFailure.code());
    }

    @Test
    void parsesOnlyThePublicFieldsOfTheBlockedUserList() throws Exception {
        var result = MAPPER.readTree("""
                {"users":[
                  {"userId":7,"username":"test_user_01","fullName":"Test User","email":"private@example.test"}
                ]}
                """);

        var users = BlockService.parseBlockedUsers(result);

        assertEquals(List.of(new BlockService.BlockedUser(7, "test_user_01", "Test User")), users);
    }

    @Test
    void rejectsMalformedBlockedUserList() throws Exception {
        var result = MAPPER.readTree("{\"users\":[{\"userId\":7,\"username\":\"test_user_01\"}]}");

        AuthFailure failure = assertThrows(AuthFailure.class, () -> BlockService.parseBlockedUsers(result));

        assertEquals("MALFORMED", failure.code());
    }

    private static AuthFailure assertFailure(java.util.concurrent.CompletableFuture<?> future) {
        CompletionException failure = assertThrows(CompletionException.class, future::join);
        return assertInstanceOf(AuthFailure.class, failure.getCause());
    }
}
