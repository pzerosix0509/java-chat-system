package com.chatapp.user.service;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Reads presence visible to the current user (friends only). */
public final class PresenceService {
    private final Supplier<HeartbeatTask> transport;

    public PresenceService(HeartbeatTask transport) {
        this(() -> transport);
    }

    public PresenceService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private PresenceService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<Set<Long>> onlineFriendIds() {
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }
        return current.request("PRESENCE_LIST", Protocol.object())
                .handle((response, failure) -> {
                    if (failure != null) throw toAuthFailure(failure);
                    return parse(response.path("result"));
                });
    }

    static Set<Long> parse(JsonNode result) {
        JsonNode friends = result.path("onlineFriends");
        if (!friends.isArray()) throw new AuthFailure("MALFORMED", "Trạng thái bạn bè không hợp lệ.");
        Set<Long> ids = new HashSet<>();
        for (JsonNode friend : friends) {
            long userId = friend.path("userId").asLong(0);
            if (userId <= 0 || friend.path("username").textValue() == null) {
                throw new AuthFailure("MALFORMED", "Trạng thái bạn bè không hợp lệ.");
            }
            ids.add(userId);
        }
        return Set.copyOf(ids);
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return new AuthFailure(remote.code(), remote.getMessage());
        if (cause instanceof TimeoutException) return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        if (cause instanceof IOException) return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        if (cause instanceof AuthFailure authFailure) return authFailure;
        return new AuthFailure("NETWORK", "Không thể tải trạng thái bạn bè.");
    }
}
