package com.chatapp.user.service;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Loads the current user's friends with the server's latest presence snapshot. */
public final class FriendService {
    public record Friend(long userId, String username, String fullName, boolean online) { }

    private final Supplier<HeartbeatTask> transport;

    public FriendService(HeartbeatTask transport) {
        this(() -> transport);
    }

    public FriendService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private FriendService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<List<Friend>> listFriends() {
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }
        return current.request("FRIENDS_LIST", Protocol.object())
                .handle((response, failure) -> {
                    if (failure != null) throw toAuthFailure(failure);
                    return parse(response.path("result"));
                });
    }

    static List<Friend> parse(JsonNode result) {
        JsonNode friends = result.path("friends");
        if (!friends.isArray()) {
            throw new AuthFailure("MALFORMED", "Danh sách bạn bè không hợp lệ.");
        }
        List<Friend> parsed = new ArrayList<>();
        for (JsonNode friend : friends) {
            long userId = friend.path("userId").asLong(0);
            String username = friend.path("username").textValue();
            String fullName = friend.path("fullName").textValue();
            if (userId <= 0 || username == null || fullName == null || !friend.path("online").isBoolean()) {
                throw new AuthFailure("MALFORMED", "Danh sách bạn bè không hợp lệ.");
            }
            parsed.add(new Friend(userId, username, fullName, friend.path("online").booleanValue()));
        }
        return List.copyOf(parsed);
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return new AuthFailure(remote.code(), remote.getMessage());
        if (cause instanceof TimeoutException) return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        if (cause instanceof IOException) return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        if (cause instanceof AuthFailure authFailure) return authFailure;
        return new AuthFailure("NETWORK", "Không thể tải danh sách bạn bè.");
    }
}
