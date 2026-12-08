package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Server-owned report queries and atomic moderation decisions. */
final class AdminSpamReports {
    private static final Logger LOG = LoggerFactory.getLogger(AdminSpamReports.class);
    private static final Set<String> STATUSES = Set.of("", "OPEN", "REVIEWED", "ACTIONED", "DISMISSED");
    private static final Set<String> DECISION_FIELDS = Set.of("reportId", "decision", "duration", "reason");
    private static final String FIELDS = """
        r.report_id, r.created_at, r.reason, r.status,
        reporter.username AS reporter_username, reporter.full_name AS reporter_name,
        accused.username AS accused_username, accused.full_name AS accused_name
        """;
    private static final String FROM = """
        FROM spam_reports r
        JOIN users reporter ON reporter.user_id = r.reporter_id
        JOIN users accused ON accused.user_id = r.reported_user_id
        """;

    static void register(MessageRouter router, DbUtil database, AdminUsers accounts, ServerSessionManager sessions) {
        router.register(DomainRequest.ADMIN_LIST_SPAM_REPORTS.name(), (payload, peer) -> {
            try (var db = database.getConnection()) {
                return list(db, payload);
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
        router.register(DomainRequest.ADMIN_GET_SPAM_REPORT.name(), (payload, peer) -> {
            long id = number(payload, "reportId", 0);
            if (id == 0) throw invalid();
            try (var db = database.getConnection()) {
                return detail(db, id);
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
        router.register(DomainRequest.ADMIN_REVIEW_SPAM_REPORT.name(), (payload, peer) -> {
            long reviewer = router.authenticatedUserId(peer);
            long id = number(payload, "reportId", 0);
            if (id == 0) throw invalid();
            Decision decision = decision(payload);
            try {
                var result = database.inTransaction(db -> review(db, accounts, id, reviewer, decision));
                if (result.lockedUserId() != 0) sessions.accountChanged(result.lockedUserId());
                return result.report();
            } catch (ReviewFailure error) {
                throw new Protocol.Failure(error.code, error.getMessage());
            } catch (AdminUsers.AdminInput error) {
                throw new Protocol.Failure(error.code, error.getMessage());
            } catch (IllegalArgumentException error) {
                throw invalid();
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
    }

    static String orderBy(String key) throws Protocol.Failure {
        return switch (key) {
            case "NEWEST" -> "r.created_at DESC, r.report_id DESC";
            case "OLDEST" -> "r.created_at ASC, r.report_id ASC";
            case "USERNAME" -> "lower(accused.username) ASC, r.report_id ASC";
            default -> throw invalid();
        };
    }

    private static ObjectNode list(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure {
        String keyword = text(payload, "keyword", "").strip();
        String status = text(payload, "status", "");
        if (keyword.length() > 50 || keyword.indexOf(0) >= 0 || !STATUSES.contains(status)) throw invalid();
        var from = date(payload, "from");
        var to = date(payload, "to");
        if (from != null && to != null && !from.isBefore(to)) throw invalid();
        String order = orderBy(text(payload, "sort", "NEWEST"));
        var result = AdminUsers.rows(db, "SELECT " + FIELDS + FROM + """
            WHERE (strpos(lower(reporter.username), lower(?)) > 0 OR strpos(lower(accused.username), lower(?)) > 0)
              AND (? = '' OR r.status = ?)
              AND (?::timestamptz IS NULL OR r.created_at >= ?::timestamptz)
              AND (?::timestamptz IS NULL OR r.created_at < ?::timestamptz)
            ORDER BY
            """ + order + " LIMIT ? OFFSET ?", keyword, keyword, status, status, from, from, to, to,
            DomainRequest.ADMIN_PAGE_SIZE + 1, number(payload, "offset", 0));
        var items = result.withArray("items");
        boolean hasNext = items.size() > DomainRequest.ADMIN_PAGE_SIZE;
        if (hasNext) items.remove(items.size() - 1);
        return result.put("hasNext", hasNext);
    }

    private static ObjectNode findDetail(Connection db, long id) throws SQLException {
        return (ObjectNode) AdminUsers.rows(db, "SELECT " + FIELDS + """
            , r.details, r.reviewed_at, reviewer.username AS reviewer_username,
            accused.status AS accused_status, accused.locked_until,
            r.message_id, m.created_at AS message_created_at, c.conversation_type,
            (m.ciphertext IS NOT NULL) AS message_encrypted, (m.deleted_at IS NOT NULL) AS message_deleted
            """ + FROM + """
            LEFT JOIN users reviewer ON reviewer.user_id = r.reviewed_by
            LEFT JOIN messages m ON m.message_id = r.message_id
            LEFT JOIN conversations c ON c.conversation_id = m.conversation_id
            WHERE r.report_id = ?
            """, id).path("items").get(0);
    }

    private static ObjectNode detail(Connection db, long id) throws SQLException, Protocol.Failure {
        var row = findDetail(db, id);
        if (row == null) throw new Protocol.Failure("NOT_FOUND", "Không tìm thấy báo cáo.");
        return row;
    }

    private record Reviewed(ObjectNode report, long lockedUserId) {}
    record Decision(String status, int lockHours, String reason) {
        boolean locksAccount() { return "ACTIONED".equals(status); }
    }

    static Decision decision(ObjectNode payload) throws Protocol.Failure {
        var fields = payload.fieldNames();
        while (fields.hasNext()) if (!DECISION_FIELDS.contains(fields.next())) throw invalid();
        String choice = text(payload, "decision", "");
        if ("DISMISS".equals(choice) && !payload.has("reason") && !payload.has("duration")) {
            return new Decision("DISMISSED", 0, "");
        }
        if (!"LOCK".equals(choice)) throw invalid();
        String reason = text(payload, "reason", "").strip();
        if (reason.isEmpty() || reason.length() > 500 || reason.indexOf(0) >= 0) throw invalid();
        int hours = switch (text(payload, "duration", "")) {
            case "24_HOURS" -> 24;
            case "3_DAYS" -> 72;
            case "7_DAYS" -> 168;
            case "30_DAYS" -> 720;
            case "PERMANENT" -> 0;
            default -> throw invalid();
        };
        return new Decision("ACTIONED", hours, reason);
    }

    private static Reviewed review(Connection db, AdminUsers accounts, long id, long reviewer, Decision decision)
            throws SQLException {
        var report = AdminUsers.rows(db,
            "SELECT reported_user_id, status FROM spam_reports WHERE report_id=? FOR UPDATE", id).path("items").path(0);
        if (report.isMissingNode()) throw new ReviewFailure("NOT_FOUND", "Không tìm thấy báo cáo.");
        if (!Set.of("OPEN", "REVIEWED").contains(report.path("status").asText())) {
            throw new ReviewFailure("CONFLICT", "Báo cáo đã được xử lý. Hãy làm mới để xem kết quả.");
        }
        long target = report.path("reported_user_id").asLong();
        if (decision.locksAccount()) {
            var lock = Protocol.object().put("userId", target).put("reason", decision.reason());
            if (decision.lockHours() > 0) {
                lock.put("until", OffsetDateTime.now().plusHours(decision.lockHours()).toString());
            }
            accounts.execute(db, "LOCK_USER", lock);
        }
        AdminUsers.update(db, """
            UPDATE spam_reports SET status=?, reviewed_by=?, reviewed_at=GREATEST(created_at, clock_timestamp())
            WHERE report_id=?
            """, decision.status(), reviewer, id);
        return new Reviewed(findDetail(db, id), decision.locksAccount() ? target : 0);
    }

    private static long number(ObjectNode p, String key, long fallback) throws Protocol.Failure {
        var value = p.get(key);
        if (value == null) return fallback;
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) throw invalid();
        return value.longValue();
    }

    private static String text(ObjectNode p, String key, String fallback) throws Protocol.Failure {
        var value = p.get(key);
        if (value == null) return fallback;
        if (!value.isTextual()) throw invalid();
        return value.textValue();
    }

    private static OffsetDateTime date(ObjectNode p, String key) throws Protocol.Failure {
        if (!p.has(key)) return null;
        try {
            return OffsetDateTime.parse(text(p, key, ""));
        } catch (DateTimeParseException error) {
            throw invalid();
        }
    }

    private static Protocol.Failure invalid() {
        return new Protocol.Failure("VALIDATION", "Dữ liệu báo cáo hoặc bộ lọc không hợp lệ.");
    }

    private static Protocol.Failure databaseFailure(SQLException error) {
        LOG.warn("Admin spam report operation failed (SQLSTATE {})", error.getSQLState());
        return new Protocol.Failure("DATABASE_ERROR", "Không thể xử lý dữ liệu báo cáo. Hãy tải lại để kiểm tra.");
    }

    private static final class ReviewFailure extends RuntimeException {
        final String code;

        ReviewFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}
