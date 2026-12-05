package com.chatapp.user.service;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** User-client service for directed block/unblock operations. */
public final class BlockService {
    public record BlockedUser(long userId, String username, String fullName) {
    }

    private final Supplier<HeartbeatTask> transport;

    public BlockService(HeartbeatTask transport) {
        this(() -> transport);
    }

    /** Session-bound variant keeps the service valid across reconnects. */
    public BlockService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private BlockService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<Void> blockUser(long userId) {
        return change(DomainRequest.BLOCK_ADD, userId);
    }

    public CompletableFuture<Void> unblockUser(long userId) {
        return change(DomainRequest.BLOCK_REMOVE, userId);
    }

    public CompletableFuture<Void> addBlock(long userId) {
        return blockUser(userId);
    }

    public CompletableFuture<Void> removeBlock(long userId) {
        return unblockUser(userId);
    }

    public CompletableFuture<List<BlockedUser>> listBlockedUsers() {
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }

        return current.request(DomainRequest.BLOCK_LIST.name(), Protocol.object())
                .handle((response, failure) -> {
                    if (failure != null) throw toAuthFailure(failure);
                    return parseBlockedUsers(response.path("result"));
                });
    }

    static List<BlockedUser> parseBlockedUsers(JsonNode result) {
        var usersNode = result.path("users");
        if (!usersNode.isArray()) {
            throw new AuthFailure("MALFORMED", "Danh sách đã block không hợp lệ.");
        }
        List<BlockedUser> users = new ArrayList<>();
        for (var user : usersNode) {
            long userId = user.path("userId").asLong(0);
            String username = user.path("username").textValue();
            String fullName = user.path("fullName").textValue();
            if (userId <= 0 || username == null || fullName == null) {
                throw new AuthFailure("MALFORMED", "Danh sách đã block không hợp lệ.");
            }
            users.add(new BlockedUser(userId, username, fullName));
        }
        return List.copyOf(users);
    }

    // Short aliases keep the service convenient for controllers and callers.
    public CompletableFuture<Void> block(long userId) {
        return blockUser(userId);
    }

    public CompletableFuture<Void> unblock(long userId) {
        return unblockUser(userId);
    }

    private CompletableFuture<Void> change(DomainRequest request, long userId) {
        if (userId <= 0) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("VALIDATION", "Tài khoản cần block không hợp lệ."));
        }
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }

        ObjectNode payload = Protocol.object().put("userId", userId);
        return current.request(request.name(), payload)
                .handle((ignored, failure) -> {
                    if (failure != null) throw toAuthFailure(failure);
                    return null;
                });
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof Protocol.Failure remote) {
            return new AuthFailure(remote.code(), remote.getMessage());
        }
        if (cause instanceof TimeoutException) {
            return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        }
        if (cause instanceof IOException) {
            return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        }
        if (cause instanceof AuthFailure authFailure) {
            return authFailure;
        }
        return new AuthFailure("NETWORK", "Không thể cập nhật trạng thái block.");
    }
}
