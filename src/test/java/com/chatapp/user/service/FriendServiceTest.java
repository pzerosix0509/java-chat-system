package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class FriendServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void reportsAnInvalidSessionWithoutOpeningARequest() {
        AuthFailure failure = assertFailure(new FriendService((HeartbeatTask) null).listFriends());

        assertEquals("INVALID_SESSION", failure.code());
    }

    @Test
    void parsesFriendsWithBothPresenceStates() throws Exception {
        var result = MAPPER.readTree("""
                {"friends":[
                  {"userId":7,"username":"online_user","fullName":"Online User","online":true},
                  {"userId":8,"username":"offline_user","fullName":"Offline User","online":false}
                ]}
                """);

        var friends = FriendService.parse(result);

        assertEquals(List.of(
                new FriendService.Friend(7, "online_user", "Online User", true),
                new FriendService.Friend(8, "offline_user", "Offline User", false)), friends);
    }

    @Test
    void rejectsFriendsWithoutAValidPresenceFlag() throws Exception {
        var result = MAPPER.readTree(""
                + "{\"friends\":[{\"userId\":7,\"username\":\"user\","
                + "\"fullName\":\"User\"}]}" );

        AuthFailure failure = assertThrows(AuthFailure.class, () -> FriendService.parse(result));

        assertEquals("MALFORMED", failure.code());
    }

    private static AuthFailure assertFailure(java.util.concurrent.CompletableFuture<?> future) {
        CompletionException failure = assertThrows(CompletionException.class, future::join);
        return assertInstanceOf(AuthFailure.class, failure.getCause());
    }
}
