package com.chatapp.admin.service;

import com.chatapp.admin.dto.GroupRow;
import com.chatapp.admin.dto.GroupRow.MemberRow;
import com.chatapp.admin.dto.UserRow.Status;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class GroupAdminService {
    public record Filters(String keyword, String sortBy, String direction) {
        public static final Filters DEFAULT = new Filters("", "NAME", "");
    }

    private final HeartbeatTask transport;

    public GroupAdminService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<List<GroupRow>> list(Filters filters) {
        return listPage(filters, new ArrayList<>());
    }

    private CompletableFuture<List<GroupRow>> listPage(Filters filters, List<GroupRow> groups) {
        var payload = Protocol.object().put("keyword", filters.keyword()).put("sortBy", filters.sortBy())
            .put("direction", filters.direction()).put("offset", groups.size());
        return request(DomainRequest.ADMIN_LIST_GROUPS, payload).thenCompose(result -> {
            result.path("items").forEach(row -> groups.add(summary(row, List.of())));
            return result.path("hasNext").asBoolean()
                ? listPage(filters, groups) : CompletableFuture.completedFuture(List.copyOf(groups));
        });
    }

    public CompletableFuture<GroupRow> detail(long groupId) {
        return detailPage(groupId, 0, new ArrayList<>());
    }

    private CompletableFuture<GroupRow> detailPage(long groupId, long after, List<MemberRow> members) {
        var payload = Protocol.object().put("conversationId", groupId).put("afterUserId", after);
        return request(DomainRequest.ADMIN_GET_GROUP, payload).thenCompose(result -> {
            result.path("items").forEach(row -> members.add(new MemberRow(
                row.path("user_id").asLong(), row.path("username").asText(), row.path("full_name").asText(),
                row.path("email").asText(), Status.valueOf(row.path("status").asText()),
                time(row.path("joined_at")).toLocalDate(), "ADMIN".equals(row.path("member_role").asText())
            )));
            return result.path("hasNext").asBoolean()
                ? detailPage(groupId, members.getLast().id(), members)
                : CompletableFuture.completedFuture(summary(result.path("group"), members));
        });
    }

    private CompletableFuture<JsonNode> request(DomainRequest action, ObjectNode payload) {
        return transport.request(action.name(), payload).thenApply(packet -> packet.path("result"));
    }

    public static String errorMessage(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        if (failure instanceof Protocol.Failure protocolFailure) return protocolFailure.getMessage();
        return "Không thể tải dữ liệu nhóm. Kiểm tra kết nối và bấm Làm mới.";
    }

    private static GroupRow summary(JsonNode row, List<MemberRow> members) {
        return new GroupRow(row.path("conversation_id").asLong(), row.path("group_name").asText(),
            row.path("creator_name").asText(), time(row.path("created_at")),
            row.path("member_count").asInt(), row.path("admin_count").asInt(), members);
    }

    private static LocalDateTime time(JsonNode node) {
        return OffsetDateTime.parse(node.asText()).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }
}
