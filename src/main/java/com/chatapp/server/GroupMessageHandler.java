package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Group chat uses the shared CHAT_* pipeline in {@link DirectMessageHandler}.
 * This handler exists as the group-chat extension point (events/policy) and keeps
 * server wiring explicit for issue #24.
 */
public final class GroupMessageHandler {
    private final ChatService service;
    private final ServerSessionManager sessions;

    public GroupMessageHandler(ChatService service, ServerSessionManager sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    public void registerHandlers(MessageRouter router) {
        // No extra request types: group chat reuses CHAT_OPEN/LIST/SEND/HISTORY/SYNC.
        // The method is intentionally present so server bootstrap can wire group chat
        // concerns without changing the router contract.
    }

    static ObjectNode packet(com.chatapp.user.repository.MessageDao.Row row) {
        return DirectMessageHandler.packet(row);
    }
}
