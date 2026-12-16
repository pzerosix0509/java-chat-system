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

import com.chatapp.admin.dto.ActivityStatRow;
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

    public CompletableFuture<List<ActivityStatRow>> activity(String keyword, LocalDate from, LocalDate to,
                                                             String comparison, Long count, String sortBy,
                                                             String direction) {
        var payload = filters(keyword, sortBy, direction);
        if (from != null) payload.put("from", from.toString());
        if (to != null) payload.put("to", to.toString());
        if (count != null) payload.put("comparison", comparison).put("count", count);
        return page(DomainRequest.ADMIN_LIST_ACTIVE_USERS, payload, row -> new ActivityStatRow(user(row),
            row.path("app_open_count").asLong(), row.path("people_chatted_with").asLong(),
            row.path("groups_chatted_in").asLong(), row.path("activity_count").asLong(),
            vietnamTime(row.path("last_activity_at"))), new ArrayList<>());
    }

    public enum MonthlyMetric { REGISTRATION, ACTIVITY }

    public CompletableFuture<List<Long>> monthly(int year, MonthlyMetric metric) {
        var request = Protocol.object().put("year", year).put("metric", metric.name());
        return transport.request(DomainRequest.ADMIN_GET_MONTHLY_STATISTICS.name(), request)
            .thenApply(packet -> monthlyValues(packet.path("result"), year));
    }

    static List<Long> monthlyValues(JsonNode result, int year) {
        var months = result.path("items");
        if (result.path("year").asInt() != year || !months.isArray() || months.size() != 12) {
            throw new IllegalArgumentException("Thiếu dữ liệu biểu đồ theo năm.");
        }
        var values = new ArrayList<Long>(12);
        for (int month = 1; month <= 12; month++) {
            var row = months.path(month - 1);
            var count = row.path("count");
            if (row.path("month").asInt() != month || !count.isIntegralNumber()
                    || !count.canConvertToLong() || count.longValue() < 0) {
                throw new IllegalArgumentException("Dữ liệu thống kê theo tháng không hợp lệ.");
            }
            values.add(count.longValue());
        }
        return List.copyOf(values);
    }

    public record RecentUser(UserRow user, LocalDateTime activityAt) {}
    public record DashboardSummary(long totalUsers, long newUsers, long activeUsers, long groups, long newGroups,
                                   long pendingReports, List<RecentUser> recentUsers, List<UserRow> newAccounts) {}

    public CompletableFuture<DashboardSummary> dashboard() {
        return transport.request(DomainRequest.ADMIN_GET_DASHBOARD_SUMMARY.name(), Protocol.object())
            .thenApply(packet -> {
                var result = packet.path("result");
                var recentUsers = new ArrayList<RecentUser>();
                result.path("recentUsers").forEach(row -> recentUsers.add(new RecentUser(user(row),
                    vietnamTime(row.path("last_activity_at")))));
                var newUsers = new ArrayList<UserRow>();
                result.path("newUsers").forEach(row -> newUsers.add(user(row)));
                return new DashboardSummary(result.path("total_users").asLong(), result.path("new_users").asLong(),
                    result.path("active_users").asLong(), result.path("groups").asLong(),
                    result.path("new_groups").asLong(), result.path("pending_reports").asLong(),
                    List.copyOf(recentUsers), List.copyOf(newUsers));
            });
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
        var timestamp = vietnamTime(row.path("created_at"));
        return new UserRow(row.path("user_id").asLong(), row.path("username").asText(),
            row.path("full_name").asText(), null, null, null, row.path("email").asText(),
            timestamp, UserRow.Status.valueOf(row.path("status").asText()));
    }

    private static LocalDateTime vietnamTime(JsonNode timestamp) {
        return OffsetDateTime.parse(timestamp.asText()).withOffsetSameInstant(ZoneOffset.ofHours(7)).toLocalDateTime();
    }

    public static String errorMessage(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure instanceof Protocol.Failure ? failure.getMessage()
            : "Không thể tải thống kê. Kiểm tra kết nối và bấm Áp dụng để thử lại.";
    }

}
