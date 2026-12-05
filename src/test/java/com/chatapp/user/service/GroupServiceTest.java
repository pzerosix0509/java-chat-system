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

class GroupServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void reportsAnInvalidSessionWithoutOpeningARequest() {
        AuthFailure failure = assertFailure(new GroupService((HeartbeatTask) null).listGroups());

        assertEquals("INVALID_SESSION", failure.code());
    }

    @Test
    void parsesGroupsAndMembershipMetadata() throws Exception {
        var groups = MAPPER.readTree("""
                {"groups":[{"conversationId":42,"groupName":"Study","createdAt":"2026-12-05T10:00:00Z",
                  "memberCount":3,"creatorId":7,"creatorUsername":"owner","role":"ADMIN","encrypted":false}]}
                """);
        var members = MAPPER.readTree("""
                {"members":[{"userId":7,"username":"owner","fullName":"Group Owner","role":"ADMIN",
                  "joinedAt":"2026-12-05T10:00:00Z","online":true}]}
                """);

        assertEquals(List.of(new GroupService.Group(42, "Study", "2026-12-05T10:00:00Z", 3,
                7, "owner", "ADMIN", false)), GroupService.parseGroups(groups));
        assertEquals(List.of(new GroupService.Member(7, "owner", "Group Owner", "ADMIN",
                "2026-12-05T10:00:00Z", true)), GroupService.parseMembers(members));
    }

    @Test
    void rejectsMalformedGroupPayload() throws Exception {
        var groups = MAPPER.readTree("{\"groups\":[{\"conversationId\":42,\"groupName\":\"Study\"}]}" );

        AuthFailure failure = assertThrows(AuthFailure.class, () -> GroupService.parseGroups(groups));

        assertEquals("MALFORMED", failure.code());
    }

    private static AuthFailure assertFailure(java.util.concurrent.CompletableFuture<?> future) {
        CompletionException failure = assertThrows(CompletionException.class, future::join);
        return assertInstanceOf(AuthFailure.class, failure.getCause());
    }
}
