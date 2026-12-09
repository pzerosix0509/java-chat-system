package com.chatapp.user.service;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Conversation discovery over the already authenticated transport. */
public final class ChatService {
    public record Conversation(long conversationId, long peerId, String username, GroupService.Group group) {
        public Conversation(long conversationId, long peerId, String username) {
            this(conversationId, peerId, username, null);
        }

        public Conversation(GroupService.Group group) {
            this(group.conversationId(), 0, "", group);
        }

        @Override public String toString() {
            return group == null ? "@" + username : group.groupName() + " · Nhóm";
        }
    }
    private final HeartbeatTask transport;
    public ChatService(HeartbeatTask transport) { this.transport = transport; }
    public CompletableFuture<Long> open(long userId) {
        return transport.request("CHAT_OPEN", Protocol.object().put("userId", userId))
                .thenApply(response -> response.at("/result/conversationId").asLong());
    }
    public CompletableFuture<List<Conversation>> list(Long after) {
        var payload = Protocol.object().put("limit", 100);
        if (after != null) payload.put("afterConversationId", after);
        return transport.request("CHAT_LIST", payload).thenApply(response -> {
            var result = new ArrayList<Conversation>();
            response.at("/result/conversations").forEach(row -> result.add(new Conversation(
                    row.path("conversationId").asLong(), row.path("peerId").asLong(), row.path("username").asText())));
            return result;
        });
    }
}
