package com.chatapp.user.service;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Client API for group creation and membership management. */
public final class GroupService {
    public record Group(long conversationId, String groupName, String createdAt, int memberCount,
                        long creatorId, String creatorUsername, String role, boolean encrypted) { }
    public record Member(long userId, String username, String fullName, String role,
                         String joinedAt, boolean online) { }
    public record Change(long conversationId, String type, long userId) {
        public boolean endsMembership(long memberId) {
            return userId == memberId && ("REMOVE".equals(type) || "LEFT".equals(type));
        }
    }

    private final Supplier<HeartbeatTask> transport;

    public GroupService(HeartbeatTask transport) { this(() -> transport); }
    public GroupService(UserSession session) { this(() -> Objects.requireNonNull(session, "session").transport()); }
    private GroupService(Supplier<HeartbeatTask> transport) { this.transport = Objects.requireNonNull(transport, "transport"); }

    public CompletableFuture<List<Group>> listGroups() {
        return request("GROUP_LIST", Protocol.object()).thenApply(response -> parseGroups(response.path("result")));
    }

    public CompletableFuture<Optional<Group>> findGroup(long conversationId) {
        return listGroups().thenApply(groups -> groups.stream()
                .filter(group -> group.conversationId() == conversationId).findFirst());
    }

    public AutoCloseable observeChanges(Consumer<Change> onChange, Runnable onReconnect) {
        HeartbeatTask current = Objects.requireNonNull(transport.get(), "transport");
        var events = current.onEvent(event -> {
            if (!"GROUP_CHANGED".equals(event.path("event").asText())) return;
            var payload = event.path("payload");
            onChange.accept(new Change(payload.path("conversationId").asLong(),
                    payload.path("change").asText(), payload.path("userId").asLong()));
        });
        var disconnected = new AtomicBoolean();
        var connection = current.observe(state -> {
            if (state == HeartbeatTask.State.RECONNECTING) disconnected.set(true);
            if (state == HeartbeatTask.State.ONLINE && disconnected.getAndSet(false)) onReconnect.run();
        });
        return () -> {
            try { events.close(); } finally { connection.close(); }
        };
    }

    public static boolean membershipDenied(Throwable failure) {
        return "FORBIDDEN".equals(toAuthFailure(failure).code());
    }

    public CompletableFuture<Long> createGroup(String name, List<String> usernames) {
        return createGroup(name,usernames,false);
    }

    public CompletableFuture<Long> createGroup(String name,List<String> usernames,boolean encrypted) {
        ObjectNode payload = Protocol.object().put("groupName", name == null ? "" : name).put("encrypted",encrypted);
        var members = payload.putArray("memberUsernames");
        if (usernames != null) usernames.forEach(members::add);
        return request("GROUP_CREATE", payload).thenApply(response -> positive(response.at("/result/conversationId"), "conversationId"));
    }

    public CompletableFuture<List<Member>> listMembers(long conversationId) {
        return request("GROUP_MEMBERS", Protocol.object().put("conversationId", conversationId))
                .thenApply(response -> parseMembers(response.path("result")));
    }

    public CompletableFuture<Void> rename(long conversationId, String name) {
        return emptyRequest("GROUP_RENAME", Protocol.object().put("conversationId", conversationId).put("groupName", name == null ? "" : name));
    }

    public CompletableFuture<Void> addMember(long conversationId, long userId) {
        return emptyRequest("GROUP_ADD_MEMBER", memberPayload(conversationId, userId));
    }

    public CompletableFuture<Void> addMember(long conversationId, String username) {
        return emptyRequest("GROUP_ADD_MEMBER", Protocol.object().put("conversationId", conversationId).put("username", username == null ? "" : username));
    }

    public CompletableFuture<Void> promoteMember(long conversationId, long userId) {
        return emptyRequest("GROUP_PROMOTE_MEMBER", memberPayload(conversationId, userId));
    }

    public CompletableFuture<Void> removeMember(long conversationId, long userId) {
        return emptyRequest("GROUP_REMOVE_MEMBER", memberPayload(conversationId, userId));
    }

    public CompletableFuture<Void> leave(long conversationId) {
        return emptyRequest("GROUP_LEAVE", Protocol.object().put("conversationId", conversationId));
    }

    static List<Group> parseGroups(JsonNode result) {
        JsonNode groups = result.path("groups");
        if (!groups.isArray()) throw malformed("Danh sách nhóm không hợp lệ.");
        List<Group> parsed = new ArrayList<>();
        for (JsonNode group : groups) {
            long id = group.path("conversationId").asLong(0);
            String name = group.path("groupName").textValue();
            String createdAt = group.path("createdAt").textValue();
            int count = group.path("memberCount").asInt(-1);
            long creatorId = group.path("creatorId").asLong(0);
            String creator = group.path("creatorUsername").textValue();
            String role = group.path("role").textValue();
            if (id <= 0 || name == null || createdAt == null || count < 1 || creatorId <= 0
                    || creator == null || role == null || !group.path("encrypted").isBoolean()) throw malformed("Danh sách nhóm không hợp lệ.");
            parsed.add(new Group(id, name, createdAt, count, creatorId, creator, role, group.path("encrypted").booleanValue()));
        }
        return List.copyOf(parsed);
    }

    static List<Member> parseMembers(JsonNode result) {
        JsonNode members = result.path("members");
        if (!members.isArray()) throw malformed("Danh sách thành viên không hợp lệ.");
        List<Member> parsed = new ArrayList<>();
        for (JsonNode member : members) {
            long id = member.path("userId").asLong(0);
            String username = member.path("username").textValue();
            String fullName = member.path("fullName").textValue();
            String role = member.path("role").textValue();
            String joinedAt = member.path("joinedAt").textValue();
            if (id <= 0 || username == null || fullName == null || role == null || joinedAt == null || !member.path("online").isBoolean()) {
                throw malformed("Danh sách thành viên không hợp lệ.");
            }
            parsed.add(new Member(id, username, fullName, role, joinedAt, member.path("online").booleanValue()));
        }
        return List.copyOf(parsed);
    }

    private CompletableFuture<ObjectNode> request(String type, ObjectNode payload) {
        HeartbeatTask current = transport.get();
        if (current == null) return CompletableFuture.failedFuture(new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        return current.request(type, payload).handle((response, failure) -> {
            if (failure != null) throw toAuthFailure(failure);
            return response;
        });
    }

    private CompletableFuture<Void> emptyRequest(String type, ObjectNode payload) { return request(type, payload).thenApply(ignored -> null); }
    private static ObjectNode memberPayload(long conversationId, long userId) { return Protocol.object().put("conversationId", conversationId).put("userId", userId); }
    private static long positive(JsonNode node, String field) { long value = node.asLong(0); if (value <= 0) throw malformed("Kết quả " + field + " không hợp lệ."); return value; }
    private static AuthFailure malformed(String message) { return new AuthFailure("MALFORMED", message); }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return new AuthFailure(remote.code(), remote.getMessage());
        if (cause instanceof TimeoutException) return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        if (cause instanceof IOException) return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        if (cause instanceof AuthFailure authFailure) return authFailure;
        return new AuthFailure("NETWORK", "Không thể cập nhật nhóm.");
    }
}
