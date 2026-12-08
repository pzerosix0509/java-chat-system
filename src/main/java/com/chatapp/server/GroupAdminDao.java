package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Read-only group views for the authenticated system administrator. */
final class GroupAdminDao {
    private static final Logger LOG = LoggerFactory.getLogger(GroupAdminDao.class);
    private static final String SUMMARY = """
        SELECT g.conversation_id, g.group_name, g.created_at, creator.full_name AS creator_name,
               counts.member_count, counts.admin_count
        FROM chat_groups g
        JOIN users creator ON creator.user_id = g.created_by
        CROSS JOIN LATERAL (
            SELECT count(*) AS member_count,
                   count(*) FILTER (WHERE m.member_role = 'ADMIN') AS admin_count
            FROM conversation_members m
            WHERE m.conversation_id = g.conversation_id AND m.left_at IS NULL
        ) counts
        """;
    private static final String MEMBERS = """
        SELECT u.user_id, u.username, u.full_name, u.email, u.status, m.joined_at, m.member_role
        FROM conversation_members m
        JOIN users u ON u.user_id = m.user_id
        WHERE m.conversation_id = ? AND m.left_at IS NULL AND m.user_id > ?
        ORDER BY m.user_id LIMIT ?
        """;

    static void register(MessageRouter router, DbUtil database) {
        router.register(DomainRequest.ADMIN_LIST_GROUPS.name(), (payload, peer) -> {
            String keyword = text(payload, "keyword", "").strip();
            if (keyword.length() > 150 || keyword.indexOf(0) >= 0) throw invalid();
            String order = orderBy(text(payload, "sortBy", "NAME"), text(payload, "direction", ""));
            long offset = number(payload, "offset", 0);
            try (Connection db = database.getConnection()) {
                return page(AdminUsers.rows(db, SUMMARY + """
                    WHERE strpos(lower(g.group_name), lower(?)) > 0
                    ORDER BY
                    """ + order + " LIMIT ? OFFSET ?", keyword, DomainRequest.ADMIN_PAGE_SIZE + 1, offset));
            } catch (SQLException failure) {
                throw databaseError(failure);
            }
        });
        router.register(DomainRequest.ADMIN_GET_GROUP.name(), (payload, peer) -> {
            long groupId = number(payload, "conversationId", 0);
            if (groupId == 0) throw invalid();
            long after = number(payload, "afterUserId", 0);
            try {
                ObjectNode result = database.inTransaction(db -> {
                    db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                    var summaries = AdminUsers.rows(db, SUMMARY + " WHERE g.conversation_id = ?", groupId);
                    if (summaries.path("items").isEmpty()) return null;
                    var detail = page(AdminUsers.rows(db, MEMBERS, groupId, after, DomainRequest.ADMIN_PAGE_SIZE + 1));
                    detail.set("group", summaries.path("items").get(0));
                    return detail;
                });
                if (result == null) throw new Protocol.Failure("NOT_FOUND", "Nhóm chat không còn tồn tại.");
                return result;
            } catch (SQLException failure) {
                throw databaseError(failure);
            }
        });
    }

    static String orderBy(String sortBy, String direction) throws Protocol.Failure {
        String column = switch (sortBy) {
            case "NAME" -> "lower(g.group_name)";
            case "CREATED" -> "g.created_at";
            default -> throw invalid();
        };
        return switch (direction) {
            case "" -> "g.conversation_id";
            case "ASC", "DESC" -> column + " " + direction + ", g.conversation_id";
            default -> throw invalid();
        };
    }

    private static ObjectNode page(ObjectNode result) {
        var items = result.withArray("items");
        boolean more = items.size() > DomainRequest.ADMIN_PAGE_SIZE;
        if (more) items.remove(items.size() - 1);
        return result.put("hasNext", more);
    }

    private static String text(ObjectNode payload, String key, String fallback) throws Protocol.Failure {
        var value = payload.get(key);
        if (value == null) return fallback;
        if (!value.isTextual()) throw invalid();
        return value.textValue();
    }

    private static long number(ObjectNode payload, String key, long fallback) throws Protocol.Failure {
        var value = payload.get(key);
        if (value == null) return fallback;
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) throw invalid();
        return value.longValue();
    }

    private static Protocol.Failure invalid() {
        return new Protocol.Failure("VALIDATION", "Bộ lọc hoặc mã nhóm không hợp lệ.");
    }

    private static Protocol.Failure databaseError(SQLException failure) {
        LOG.warn("Cannot read admin groups (SQLSTATE {})", failure.getSQLState());
        return new Protocol.Failure("DATABASE_ERROR", "Không thể tải nhóm. Vui lòng thử lại.");
    }
}
