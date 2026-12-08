package com.chatapp.admin.service;

import com.chatapp.admin.dto.SpamReportRow;
import com.chatapp.admin.dto.SpamReportRow.*;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class SpamReportService {
    public record Filters(String keyword, LocalDate from, LocalDate to, String status, String sort) {
        public static final Filters DEFAULT = new Filters("", null, null, "", "NEWEST");
    }

    private final HeartbeatTask transport;

    public SpamReportService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<List<SpamReportRow>> list(Filters filters) {
        var zone = ZoneId.systemDefault();
        var payload = Protocol.object().put("keyword", filters.keyword()).put("status", filters.status())
            .put("sort", filters.sort());
        if (filters.from() != null) payload.put("from", filters.from().atStartOfDay(zone).toInstant().toString());
        if (filters.to() != null) payload.put("to", filters.to().plusDays(1).atStartOfDay(zone).toInstant().toString());
        return page(payload, new ArrayList<>());
    }

    private CompletableFuture<List<SpamReportRow>> page(ObjectNode payload, List<SpamReportRow> reports) {
        return request(DomainRequest.ADMIN_LIST_SPAM_REPORTS, payload.deepCopy().put("offset", reports.size()))
            .thenCompose(result -> {
                result.path("items").forEach(item -> reports.add(read(item, false)));
                return result.path("hasNext").asBoolean()
                    ? page(payload, reports) : CompletableFuture.completedFuture(List.copyOf(reports));
            });
    }

    public CompletableFuture<SpamReportRow> detail(long id) {
        return request(DomainRequest.ADMIN_GET_SPAM_REPORT, Protocol.object().put("reportId", id))
            .thenApply(result -> read(result, true));
    }

    public CompletableFuture<SpamReportRow> review(long id, String duration, String reason) {
        var payload = Protocol.object().put("reportId", id).put("decision", duration == null ? "DISMISS" : "LOCK");
        if (duration != null) payload.put("duration", duration).put("reason", reason);
        return request(DomainRequest.ADMIN_REVIEW_SPAM_REPORT, payload).thenApply(result -> read(result, true));
    }

    private CompletableFuture<JsonNode> request(DomainRequest action, ObjectNode payload) {
        return transport.request(action.name(), payload).thenApply(packet -> packet.path("result"));
    }

    public static String errorMessage(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error instanceof Protocol.Failure ? error.getMessage()
            : "Mất kết nối hoặc hết thời gian chờ. Hãy làm mới để kiểm tra kết quả.";
    }

    private static SpamReportRow read(JsonNode row, boolean detailed) {
        Detail detail = detailed ? new Detail(row.path("details").asText(""), row.path("reviewer_username").asText(""),
            time(row.path("reviewed_at")), row.path("accused_status").asText(), time(row.path("locked_until")),
            row.hasNonNull("message_id") ? row.path("message_id").asLong() : null,
            time(row.path("message_created_at")), row.path("conversation_type").asText(""),
            row.path("message_encrypted").asBoolean(), row.path("message_deleted").asBoolean()) : null;
        return new SpamReportRow(row.path("report_id").asLong(), time(row.path("created_at")),
            new Party(row.path("reporter_username").asText(), row.path("reporter_name").asText()),
            new Party(row.path("accused_username").asText(), row.path("accused_name").asText()),
            row.path("reason").asText(), Status.valueOf(row.path("status").asText()), detail);
    }

    private static LocalDateTime time(JsonNode value) {
        return value.isTextual()
            ? OffsetDateTime.parse(value.asText()).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() : null;
    }
}
