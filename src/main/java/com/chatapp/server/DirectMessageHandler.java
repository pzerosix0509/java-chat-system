package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.MessageDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.LoggerFactory;

/** Authenticated direct and group chat. No sender identity is accepted from the packet. */
public final class DirectMessageHandler {
    private final ChatService service;
    private final ServerSessionManager sessions;

    DirectMessageHandler(ChatService service, ServerSessionManager sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    public void registerHandlers(MessageRouter router) {
        for (String type : new String[]{"CHAT_OPEN", "CHAT_LIST", "CHAT_SEND", "CHAT_HISTORY", "CHAT_SYNC", "CHAT_HIDE", "CHAT_CLEAR", "CHAT_SEARCH"}) {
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

            if (type.equals("CHAT_SEARCH")) {
                var includeEncrypted = payload.path("includeEncrypted");
                if (!includeEncrypted.isMissingNode() && !includeEncrypted.isBoolean()) {
                    throw new IllegalArgumentException("Invalid includeEncrypted flag");
                }
                // Newest id first; trim the tail and return the last retained id as cursor.
                return pagePacket(service.search(actor, session, cursor(payload,"conversationId"),
                        text(payload,"term"), cursor(payload,"beforeMessageId"), limit(payload),
                        includeEncrypted.asBoolean()), true);
            }
            long conversation = positive(payload, "conversationId");
            if (type.equals("CHAT_HIDE")) {
                service.hide(actor,session,conversation,messageIds(payload));
                return Protocol.object().put("ok",true);
            }
            if (type.equals("CHAT_CLEAR")) {
                service.clear(actor,session,conversation);
                return Protocol.object().put("ok",true);
            }
            if (type.equals("CHAT_SEND")) {
                var sent = payload.has("ciphertext")
                        ? service.sendEncrypted(actor,session,conversation,text(payload,"clientMessageId"),
                            GroupKeyHandler.bytes(payload,"ciphertext",16016),GroupKeyHandler.bytes(payload,"nonce",12),
                            text(payload,"algorithm"),Math.toIntExact(positive(payload,"keyVersion")))
                        : service.send(actor, session, conversation, text(payload, "clientMessageId"), text(payload, "text"));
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
        } catch (IllegalArgumentException | ArithmeticException failure) {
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
        var result = Protocol.object().put("messageId", row.messageId()).put("conversationId", row.conversationId())
                .put("senderId", row.senderId()).put("clientMessageId", row.clientMessageId())
                .put("createdAt", row.createdAt().toString());
        if (row.senderUsername() != null) result.put("senderUsername", row.senderUsername());
        if(row.ciphertext()!=null)return result.put("ciphertext",java.util.Base64.getEncoder().encodeToString(row.ciphertext()))
                .put("nonce",java.util.Base64.getEncoder().encodeToString(row.nonce())).put("algorithm",row.algorithm()).put("keyVersion",row.keyVersion());
        return result.put("text",row.text());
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

    static java.util.List<Long> messageIds(ObjectNode payload) throws Protocol.Failure {
        var array = payload.get("messageIds");
        if (array == null || !array.isArray() || array.isEmpty() || array.size()>100)
            throw new Protocol.Failure("VALIDATION", "Chọn từ 1 đến 100 tin nhắn.");
        var ids = new java.util.ArrayList<Long>();
        for (var id : array) {
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue()<=0)
                throw new Protocol.Failure("VALIDATION", "Mã tin nhắn không hợp lệ.");
            ids.add(id.longValue());
        }
        return ids;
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
