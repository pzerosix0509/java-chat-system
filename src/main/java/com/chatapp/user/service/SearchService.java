package com.chatapp.user.service;

import com.chatapp.common.constant.FriendRelationship;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

/** User-client service for the authenticated user search endpoint. */
public final class SearchService {
    private static final int MAX_PAGE_SIZE = 50;

    public record UserResult(long userId, String username, String fullName, FriendRelationship relationship) {
    }

    public record SearchPage(List<UserResult> users, long total, int page, int pageSize, boolean hasNext) {
        public SearchPage {
            users = List.copyOf(users);
        }
    }

    private final HeartbeatTask transport;

    public SearchService(HeartbeatTask transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<SearchPage> searchUsers(String keyword, int page, int pageSize) {
        if (keyword == null || keyword.strip().isEmpty()) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("VALIDATION", "Từ khóa tìm kiếm không được để trống."));
        }
        if (page < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            return CompletableFuture.failedFuture(
                    new AuthFailure("VALIDATION", "Phân trang không hợp lệ."));
        }

        ObjectNode payload = Protocol.object()
                .put("keyword", keyword.strip())
                .put("page", page)
                .put("pageSize", pageSize);
        return transport.request(DomainRequest.USER_SEARCH.name(), payload)
                .handle((response, failure) -> {
                    if (failure != null) throw toAuthFailure(failure);
                    return readPage(response.path("result"));
                });
    }

    private static SearchPage readPage(JsonNode result) {
        JsonNode usersNode = result.path("users");
        if (!usersNode.isArray()
                || !result.path("page").canConvertToInt()
                || !result.path("pageSize").canConvertToInt()
                || !result.path("total").canConvertToLong()
                || !result.path("hasNext").isBoolean()) {
            throw new AuthFailure("MALFORMED", "Kết quả tìm kiếm không hợp lệ.");
        }

        List<UserResult> users = new ArrayList<>();
        for (JsonNode user : usersNode) {
            long userId = user.path("userId").asLong(0);
            String username = user.path("username").textValue();
            String fullName = user.path("fullName").textValue();
            if (userId <= 0 || username == null || fullName == null) {
                throw new AuthFailure("MALFORMED", "Kết quả tìm kiếm không hợp lệ.");
            }
            try {
                var relationship = FriendRelationship.valueOf(user.path("relationship").asText("NONE"));
                users.add(new UserResult(userId, username, fullName, relationship));
            } catch (IllegalArgumentException failure) {
                throw new AuthFailure("MALFORMED", "Trạng thái kết bạn không hợp lệ.");
            }
        }
        return new SearchPage(
                users,
                result.path("total").longValue(),
                result.path("page").intValue(),
                result.path("pageSize").intValue(),
                result.path("hasNext").booleanValue());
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
        return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
    }
}
