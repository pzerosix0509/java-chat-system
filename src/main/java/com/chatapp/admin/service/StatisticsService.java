package com.chatapp.admin.service;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.chatapp.admin.dto.FriendStatRow;
import com.chatapp.admin.dto.RegistrationStatRow;
import com.chatapp.admin.dto.UserRow;

public final class StatisticsService {

    private final HeartbeatTask transport;

    public StatisticsService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<List<RegistrationStatRow>> registrations(String keyword, LocalDate from, LocalDate to,
                                                                       String sortBy, String direction) {
        var payload = filters(keyword, sortBy, direction);
        if (from != null) payload.put("from", from.toString());
        if (to != null) payload.put("to", to.toString());
        return page(DomainRequest.ADMIN_LIST_NEW_USERS, payload, row -> {
            var user = user(row);
            return new RegistrationStatRow(user, user.getCreatedAt());
        }, new ArrayList<>());
    }

    public CompletableFuture<List<FriendStatRow>> friends(String keyword, String comparison, Long count,
                                                           String sortBy, String direction) {
        var payload = filters(keyword, sortBy, direction);
        if (count != null) payload.put("comparison", comparison).put("count", count);
        return page(DomainRequest.ADMIN_LIST_FRIEND_COUNTS, payload, row -> new FriendStatRow(user(row),
            row.path("direct_friends_count").asLong(), row.path("friends_of_friends_count").asLong(),
            row.path("network_size_including_friends_of_friends").asLong()), new ArrayList<>());
    }

    private static ObjectNode filters(String keyword, String sortBy, String direction) {
        return Protocol.object().put("keyword", keyword).put("sortBy", sortBy).put("direction", direction);
    }

    private <T> CompletableFuture<List<T>> page(DomainRequest type, ObjectNode filters,
                                                 Function<JsonNode, T> read, List<T> items) {
        return transport.request(type.name(), filters.deepCopy().put("offset", items.size())).thenCompose(packet -> {
            var result = packet.path("result");
            result.path("items").forEach(row -> items.add(read.apply(row)));
            return result.path("hasNext").asBoolean() ? page(type, filters, read, items)
                : CompletableFuture.completedFuture(List.copyOf(items));
        });
    }

    private static UserRow user(JsonNode row) {
        var timestamp = OffsetDateTime.parse(row.path("created_at").asText())
            .withOffsetSameInstant(ZoneOffset.ofHours(7)).toLocalDateTime();
        return new UserRow(row.path("user_id").asLong(), row.path("username").asText(),
            row.path("full_name").asText(), null, null, null, row.path("email").asText(),
            timestamp, UserRow.Status.valueOf(row.path("status").asText()));
    }

    public static String errorMessage(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure instanceof Protocol.Failure ? failure.getMessage()
            : "Không thể tải thống kê. Kiểm tra kết nối và bấm Áp dụng để thử lại.";
    }

}
