package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.MessageDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.LoggerFactory;

/** Authenticated direct chat. No sender identity is accepted from the packet. */
public final class DirectMessageHandler {
    private final ChatService service;
    private final ServerSessionManager sessions;

    DirectMessageHandler(ChatService service, ServerSessionManager sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    public void registerHandlers(MessageRouter router) {
        for (String type : new String[]{"CHAT_OPEN", "CHAT_LIST", "CHAT_SEND", "CHAT_HISTORY", "CHAT_SYNC"}) {
            router.register(type, (payload, peer) -> handle(router, type, payload, peer));
        }
    }

    private ObjectNode handle(MessageRouter router, String type, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long actor = router.authenticatedUserId(peer);
        var session = sessions.boundSessionKey(actor, peer);
        try {
            if (type.equals("CHAT_OPEN")) {
                return Protocol.object().put("conversationId", service.open(actor, session, positive(payload, "userId")));
            }
            if (type.equals("CHAT_LIST")) {
                var result = Protocol.object();
                var rows = result.putArray("conversations");
                Long after = cursor(payload, "afterConversationId");
                var page = service.list(actor, session, after == null ? 0 : after, limit(payload));
                page.forEach(row -> rows.addObject().put("conversationId", row.conversationId())
                        .put("peerId", row.peerId()).put("username", row.username()));
                if (!page.isEmpty()) result.put("nextCursor", page.getLast().conversationId());
                return result;
            }
            long conversation = positive(payload, "conversationId");
            if (type.equals("CHAT_SEND")) {
                var sent = service.send(actor, session, conversation, text(payload, "clientMessageId"), text(payload, "text"));
                // inTransaction has committed before either ACK or best-effort notification.
                sessions.chatMessage(sent.recipients(), sent.message(), service);
                return packet(sent.message());
            }
            boolean forward = type.equals("CHAT_SYNC");
            var page = service.history(actor, session, conversation,
                    cursor(payload, forward ? "afterMessageId" : "beforeMessageId"), limit(payload), forward);
            return pagePacket(page, forward);
        } catch (MessageDao.Rejected failure) {
            throw new Protocol.Failure(failure.code, "Không thể truy cập hội thoại hoặc yêu cầu bị xung đột.");
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", "Nội dung hoặc phân trang không hợp lệ (tin tối đa 4000 ký tự).");
        } catch (SQLException failure) {
            LoggerFactory.getLogger(DirectMessageHandler.class).error("Direct chat failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể lưu/tải tin nhắn. Hãy thử lại.");
        }
    }

    static ObjectNode pagePacket(java.util.List<MessageDao.Row> page, boolean forward) {
        // A page of 100 long messages can exceed the protocol's 64 KiB frame.
        // Keep the nearest rows in the requested direction; the returned cursor continues exactly there.
        var nodes = new java.util.ArrayList<ObjectNode>();
        int bytes = 0;
        for (var row : page) {
            var node = packet(row);
            nodes.add(node);
            bytes += wireSize(node);
        }
        while (bytes > Protocol.MAX_FRAME_BYTES - 2048) {
            var removed = forward ? nodes.removeLast() : nodes.removeFirst();
            bytes -= wireSize(removed);
        }
        var result = Protocol.object();
        var rows = result.putArray("messages");
        nodes.forEach(rows::add);
        if (!nodes.isEmpty()) result.put("nextCursor", (forward ? nodes.getLast() : nodes.getFirst()).path("messageId").asLong());
        return result;
    }

    private static int wireSize(ObjectNode node) {
        return node.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
    }

    static ObjectNode packet(MessageDao.Row row) {
        return Protocol.object().put("messageId", row.messageId()).put("conversationId", row.conversationId())
                .put("senderId", row.senderId()).put("clientMessageId", row.clientMessageId())
                .put("text", row.text()).put("createdAt", row.createdAt().toString());
    }

    static long positive(ObjectNode payload, String field) throws Protocol.Failure {
        var value = payload.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0)
            throw new Protocol.Failure("VALIDATION", field + " không hợp lệ.");
        return value.longValue();
    }

    static Long cursor(ObjectNode payload, String field) throws Protocol.Failure {
        return !payload.hasNonNull(field) ? null : positive(payload, field);
    }

    static int limit(ObjectNode payload) throws Protocol.Failure {
        long value = payload.has("limit") ? positive(payload, "limit") : 20;
        if (value > 100) throw new Protocol.Failure("VALIDATION", "limit phải từ 1 đến 100.");
        return (int) value;
    }

    static String text(ObjectNode payload, String field) throws Protocol.Failure {
        var value = payload.get(field);
        if (value == null || !value.isTextual()) throw new Protocol.Failure("VALIDATION", field + " không hợp lệ.");
        return value.textValue();
    }
}
