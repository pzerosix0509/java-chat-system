package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class StatisticsDao {
    private static final Logger LOG = LoggerFactory.getLogger(StatisticsDao.class);
    private static final ZoneOffset VIETNAM = ZoneOffset.ofHours(7);
    private static final String USER_COLUMNS = "u.user_id, u.username, u.full_name, u.email, u.status, u.created_at";
    private static final String USER_FILTER = """
        WHERE u.status <> 'DELETED' AND
        """ + AdminUsers.TARGET + """
        AND (strpos(lower(u.full_name), lower(?)) > 0 OR strpos(lower(u.username), lower(?)) > 0)
        """;

    static void register(MessageRouter router, DbUtil database) {
        router.register(DomainRequest.ADMIN_LIST_NEW_USERS.name(), (payload, peer) -> {
            try (var db = database.getConnection()) {
                return registrations(db, payload);
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
        router.register(DomainRequest.ADMIN_LIST_FRIEND_COUNTS.name(), (payload, peer) -> {
            try (var db = database.getConnection()) {
                return friends(db, payload);
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
    }

    private static ObjectNode registrations(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure {
        var dates = dateRange(date(payload, "from"), date(payload, "to"));
        var keyword = keyword(payload);
        String order = orderBy(text(payload, "sortBy", "CREATED"), text(payload, "direction", "DESC"), false);
        return page(AdminUsers.rows(db, "SELECT " + USER_COLUMNS + " FROM users u " + USER_FILTER + """
            AND (?::timestamptz IS NULL OR u.created_at >= ?::timestamptz)
            AND (?::timestamptz IS NULL OR u.created_at < ?::timestamptz)
            ORDER BY
            """ + order + " LIMIT ? OFFSET ?", keyword, keyword, dates.start(), dates.start(),
            dates.endExclusive(), dates.endExclusive(), DomainRequest.ADMIN_PAGE_SIZE + 1, offset(payload)));
    }

    private static ObjectNode friends(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure {
        var keyword = keyword(payload);
        Long threshold = nonnegative(payload, "count");
        String comparison = text(payload, "comparison", "");
        if ((threshold == null) != comparison.isEmpty()) throw invalid();
        String condition = threshold == null ? "" : " AND v.direct_friends_count " + operator(comparison) + " ? ";
        String order = orderBy(text(payload, "sortBy", "NAME"), text(payload, "direction", "ASC"), true);
        String sql = "SELECT " + USER_COLUMNS + """
            , v.direct_friends_count, v.friends_of_friends_count, v.network_size_including_friends_of_friends
            FROM users u JOIN v_user_friend_counts v ON v.user_id = u.user_id
            """ + USER_FILTER + condition + " ORDER BY " + order + " LIMIT ? OFFSET ?";
        int amount = DomainRequest.ADMIN_PAGE_SIZE + 1;
        long offset = offset(payload);
        return page(threshold == null ? AdminUsers.rows(db, sql, keyword, keyword, amount, offset)
            : AdminUsers.rows(db, sql, keyword, keyword, threshold, amount, offset));
    }

    record DateRange(OffsetDateTime start, OffsetDateTime endExclusive) {}

    static DateRange dateRange(LocalDate from, LocalDate to) throws Protocol.Failure {
        if ((from != null && !supportedDate(from)) || (to != null && !supportedDate(to))
                || (from != null && to != null && from.isAfter(to))) throw invalid();
        return new DateRange(from == null ? null : from.atStartOfDay().atOffset(VIETNAM),
            to == null ? null : to.plusDays(1).atStartOfDay().atOffset(VIETNAM));
    }

    private static boolean supportedDate(LocalDate date) {
        return date.getYear() >= 1 && date.getYear() <= 9999;
    }

    static String operator(String comparison) throws Protocol.Failure {
        return switch (comparison) {
            case "EQ" -> "=";
            case "LT" -> "<";
            case "GT" -> ">";
            default -> throw invalid();
        };
    }

    static String orderBy(String field, String direction, boolean friends) throws Protocol.Failure {
        String column = switch (field) {
            case "NAME" -> "lower(u.full_name)";
            case "CREATED" -> "u.created_at";
            case "DIRECT" -> {
                if (!friends) throw invalid();
                yield "v.direct_friends_count";
            }
            default -> throw invalid();
        };
        if (!"ASC".equals(direction) && !"DESC".equals(direction)) throw invalid();
        return column + " " + direction + ", u.user_id ASC";
    }

    private static ObjectNode page(ObjectNode result) {
        var items = result.withArray("items");
        boolean more = items.size() > DomainRequest.ADMIN_PAGE_SIZE;
        if (more) items.remove(items.size() - 1);
        return result.put("hasNext", more);
    }

    private static String keyword(ObjectNode payload) throws Protocol.Failure {
        String keyword = text(payload, "keyword", "").strip();
        if (keyword.length() > 150 || keyword.indexOf(0) >= 0) throw invalid();
        return keyword;
    }

    private static String text(ObjectNode payload, String key, String fallback) throws Protocol.Failure {
        var node = payload.get(key);
        if (node == null) return fallback;
        if (!node.isTextual()) throw invalid();
        return node.textValue();
    }

    private static LocalDate date(ObjectNode payload, String key) throws Protocol.Failure {
        if (!payload.has(key)) return null;
        try {
            return LocalDate.parse(text(payload, key, ""));
        } catch (DateTimeParseException error) {
            throw invalid();
        }
    }

    static Long nonnegative(ObjectNode payload, String key) throws Protocol.Failure {
        var node = payload.get(key);
        if (node == null) return null;
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0) throw invalid();
        return node.longValue();
    }

    private static long offset(ObjectNode payload) throws Protocol.Failure {
        Long value = nonnegative(payload, "offset");
        return value == null ? 0 : value;
    }

    private static Protocol.Failure invalid() {
        return new Protocol.Failure("VALIDATION", "Bộ lọc thống kê không hợp lệ.");
    }

    private static Protocol.Failure databaseFailure(SQLException error) {
        LOG.warn("Cannot load admin statistics (SQLSTATE {})", error.getSQLState());
        return new Protocol.Failure("DATABASE_ERROR", "Không thể tải thống kê. Vui lòng thử lại.");
    }
}
