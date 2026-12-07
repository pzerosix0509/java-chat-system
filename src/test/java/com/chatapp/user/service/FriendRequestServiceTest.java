package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class FriendRequestServiceTest {
    @Test
    void parsesIncomingRequestsAndPreservesIdsAndTimestamp() {
        var result = Protocol.object();
        var rows = result.putArray("requests");
        assertTrue(FriendRequestService.parse(result).isEmpty());

        var sent = OffsetDateTime.parse("2026-12-01T09:10:11+07:00");
        rows.addObject().put("requestId", Long.MAX_VALUE).put("senderId", 42)
                .put("username", "test_an").put("fullName", "Nguyễn An").put("createdAt", sent.toString());
        assertEquals(List.of(new FriendRequestService.Incoming(Long.MAX_VALUE, 42, "test_an", "Nguyễn An", sent)),
                FriendRequestService.parse(result));
    }

    @Test
    void rejectsMalformedRequestData() {
        assertEquals("MALFORMED", assertThrows(AuthFailure.class,
                () -> FriendRequestService.parse(Protocol.object())).code());
        var result = Protocol.object();
        var row = result.putArray("requests").addObject();
        assertThrows(AuthFailure.class, () -> FriendRequestService.parse(result));
        row.put("requestId", 1).put("senderId", 2).put("username", "an").put("fullName", "Nguyễn An")
                .put("createdAt", "invalid");
        assertThrows(AuthFailure.class, () -> FriendRequestService.parse(result));
    }
}
