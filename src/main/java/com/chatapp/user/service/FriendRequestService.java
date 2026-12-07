package com.chatapp.user.service;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Client for the authenticated friendship endpoints. */
public final class FriendRequestService {
    public record Incoming(long requestId, long senderId, String username, String fullName,
                           OffsetDateTime createdAt) { }

    private final HeartbeatTask transport;

    public FriendRequestService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<List<Incoming>> listIncoming() {
        return request(DomainRequest.FRIEND_REQUESTS_LIST, Protocol.object()).thenApply(FriendRequestService::parse);
    }

    public CompletableFuture<Void> send(long userId) {
        return change(DomainRequest.FRIEND_REQUEST, "userId", userId);
    }

    public CompletableFuture<Void> respond(long requestId, boolean accept) {
        return change(accept ? DomainRequest.FRIEND_ACCEPT : DomainRequest.FRIEND_REJECT, "requestId", requestId);
    }

    public CompletableFuture<Void> unfriend(long userId) {
        return change(DomainRequest.FRIEND_REMOVE, "userId", userId);
    }

    private CompletableFuture<Void> change(DomainRequest type, String field, long id) {
        return request(type, Protocol.object().put(field, id)).thenApply(ignored -> null);
    }

    private CompletableFuture<JsonNode> request(DomainRequest type, ObjectNode payload) {
        return transport.request(type.name(), payload).handle((response, failure) -> {
            if (failure == null) return response.path("result");
            Throwable cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof Protocol.Failure remote) throw new AuthFailure(remote.code(), remote.getMessage());
            throw new CompletionException(cause);
        });
    }

    static List<Incoming> parse(JsonNode result) {
        var requests = result.path("requests");
        if (!requests.isArray()) throw malformed();
        List<Incoming> parsed = new ArrayList<>();
        for (var row : requests) {
            long requestId = row.path("requestId").asLong();
            long senderId = row.path("senderId").asLong();
            String username = row.path("username").textValue();
            String fullName = row.path("fullName").textValue();
            String createdAt = row.path("createdAt").textValue();
            if (requestId <= 0 || senderId <= 0 || username == null || fullName == null || createdAt == null) {
                throw malformed();
            }
            try {
                parsed.add(new Incoming(requestId, senderId, username, fullName, OffsetDateTime.parse(createdAt)));
            } catch (DateTimeParseException failure) {
                throw malformed();
            }
        }
        return List.copyOf(parsed);
    }

    private static AuthFailure malformed() {
        return new AuthFailure("MALFORMED", "Danh sách lời mời kết bạn không hợp lệ.");
    }

    /** Reload on push and after reconnect, including the first online snapshot. */
    public static AutoCloseable watch(HeartbeatTask transport, Runnable onChange, Runnable onPresence) {
        var events = transport.onEvent(event -> {
            switch (event.path("event").asText()) {
                case "FRIENDSHIP_CHANGED" -> onChange.run();
                case "PRESENCE_CHANGED" -> onPresence.run();
                default -> { }
            }
        });
        var connection = transport.observe(state -> {
            if (state == HeartbeatTask.State.ONLINE) onChange.run();
        });
        return () -> {
            try { events.close(); } finally { connection.close(); }
        };
    }
}
