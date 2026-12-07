package com.chatapp.server;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.MessageDao;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class GroupChatServerTest {
    @Test
    void sentKeepsRecipientsForGroupFanout() {
        var row = new MessageDao.Row(9L, 42L, 1L, "c1", "hello", Instant.parse("2026-12-06T10:00:00Z"));
        var sent = new ChatService.Sent(row, List.of(2L, 3L, 4L));

        assertEquals(42L, sent.message().conversationId());
        assertEquals(List.of(2L, 3L, 4L), sent.recipients());
        assertEquals(2L, sent.recipient(), "direct-chat compatibility should keep first recipient");
    }

    @Test
    void packetContainsGroupMessageFields() throws Exception {
        var row = new MessageDao.Row(9L, 42L, 7L, "client-1", "xin chao", Instant.parse("2026-12-06T10:00:00Z"));
        var node = DirectMessageHandler.packet(row);

        assertEquals(9L, node.path("messageId").asLong());
        assertEquals(42L, node.path("conversationId").asLong());
        assertEquals(7L, node.path("senderId").asLong());
        assertEquals("client-1", node.path("clientMessageId").asText());
        assertEquals("xin chao", node.path("text").asText());
        assertEquals("2026-12-06T10:00:00Z", node.path("createdAt").asText());
    }

    @Test
    void groupMessageHandlerPacketDelegates() {
        var row = new MessageDao.Row(1L, 2L, 3L, "c", "t", Instant.parse("2026-12-06T10:00:00Z"));
        assertEquals(DirectMessageHandler.packet(row), GroupMessageHandler.packet(row));
    }

    @Test
    void pagePacketKeepsCursorForHistory() {
        var rows = List.of(
                new MessageDao.Row(10L, 5L, 1L, "a", "one", Instant.parse("2026-12-06T10:00:00Z")),
                new MessageDao.Row(11L, 5L, 2L, "b", "two", Instant.parse("2026-12-06T10:01:00Z"))
        );

        var page = DirectMessageHandler.pagePacket(rows, false);
        assertEquals(2, page.path("messages").size());
        assertEquals(10L, page.path("nextCursor").asLong());

        var forward = DirectMessageHandler.pagePacket(rows, true);
        assertEquals(11L, forward.path("nextCursor").asLong());
    }
}
