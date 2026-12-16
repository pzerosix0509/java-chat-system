package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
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

    static void register(MessageRouter router, DbUtil database, Clock clock) {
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
        register(router, database, DomainRequest.ADMIN_LIST_ACTIVE_USERS, StatisticsDao::activity);
        register(router, database, DomainRequest.ADMIN_GET_MONTHLY_STATISTICS, StatisticsDao::monthly);
        register(router, database, DomainRequest.ADMIN_GET_DASHBOARD_SUMMARY,
            (db, payload) -> dashboard(db, YearMonth.now(clock.withZone(VIETNAM))));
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

    private static final String REPORT_USERS = "u.status <> 'DELETED' AND " + AdminUsers.TARGET;

    @FunctionalInterface
    private interface ReportQuery {
        ObjectNode execute(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure;
    }

    private static void register(MessageRouter router, DbUtil database, DomainRequest request, ReportQuery query) {
        router.register(request.name(), (payload, peer) -> {
            try (var db = database.getConnection()) {
                return query.execute(db, payload);
            } catch (SQLException error) {
                throw databaseFailure(error);
            }
        });
    }

    static ObjectNode activity(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure {
        var dates = dateRange(date(payload, "from"), date(payload, "to"));
        var keyword = keyword(payload);
        Long threshold = nonnegative(payload, "count");
        String comparison = text(payload, "comparison", "");
        if ((threshold == null) != comparison.isEmpty()) throw invalid();
        String order = orderBy(text(payload, "sortBy", "CREATED"), text(payload, "direction", "DESC"), false);
        String condition = threshold == null ? "" : " AND a.activity_count " + operator(comparison) + " ?";
        String sql = """
            WITH bounds AS (SELECT ?::timestamptz AS start_at, ?::timestamptz AS end_at),
            opens AS (
                SELECT s.user_id, count(*) AS app_open_count, max(s.started_at) AS last_open
                FROM user_sessions s CROSS JOIN bounds b
                WHERE s.login_role = 'USER' AND (b.start_at IS NULL OR s.started_at >= b.start_at)
                    AND (b.end_at IS NULL OR s.started_at < b.end_at)
                GROUP BY s.user_id
            ), chats AS (
                SELECT m.sender_id AS user_id, count(*) AS messages_sent, max(m.created_at) AS last_send,
                    count(DISTINCT CASE
                        WHEN d.user_low_id = m.sender_id THEN d.user_high_id
                        WHEN d.user_high_id = m.sender_id THEN d.user_low_id
                    END) AS people_chatted_with,
                    count(DISTINCT g.conversation_id) AS groups_chatted_in
                FROM messages m LEFT JOIN direct_conversations d USING (conversation_id)
                    LEFT JOIN chat_groups g USING (conversation_id) CROSS JOIN bounds b
                WHERE m.message_type = 'TEXT' AND (b.start_at IS NULL OR m.created_at >= b.start_at)
                    AND (b.end_at IS NULL OR m.created_at < b.end_at)
                GROUP BY m.sender_id
            ), activity AS (
                SELECT user_id, coalesce(o.app_open_count, 0) AS app_open_count,
                    coalesce(c.people_chatted_with, 0) AS people_chatted_with,
                    coalesce(c.groups_chatted_in, 0) AS groups_chatted_in,
                    coalesce(o.app_open_count, 0) + coalesce(c.messages_sent, 0) AS activity_count,
                    greatest(o.last_open, c.last_send) AS last_activity_at
                FROM opens o FULL JOIN chats c USING (user_id)
            )
            SELECT
            """ + USER_COLUMNS + """
                , a.app_open_count, a.people_chatted_with, a.groups_chatted_in, a.activity_count, a.last_activity_at
            FROM activity a JOIN users u USING (user_id)
            """ + USER_FILTER + condition + " ORDER BY " + order + " LIMIT ? OFFSET ?";
        int amount = DomainRequest.ADMIN_PAGE_SIZE + 1;
        long offset = offset(payload);
        return page(threshold == null
            ? AdminUsers.rows(db, sql, dates.start(), dates.endExclusive(), keyword, keyword, amount, offset)
            : AdminUsers.rows(db, sql, dates.start(), dates.endExclusive(), keyword, keyword, threshold, amount, offset));
    }

    static DateRange yearRange(long year) throws Protocol.Failure {
        if (year < 1 || year > 9999) throw invalid();
        int selectedYear = (int) year;
        return dateRange(LocalDate.of(selectedYear, 1, 1), LocalDate.of(selectedYear, 12, 31));
    }

    static ObjectNode monthly(Connection db, ObjectNode payload) throws SQLException, Protocol.Failure {
        Long year = nonnegative(payload, "year");
        var bounds = yearRange(year == null ? 0 : year);
        String metric = text(payload, "metric", "");
        String events = switch (metric) {
            case "REGISTRATION" -> "SELECT u.user_id, u.created_at AS happened_at FROM users u WHERE " + REPORT_USERS;
            case "ACTIVITY" -> """
                SELECT s.user_id, s.started_at AS happened_at
                FROM user_sessions s JOIN users u USING (user_id)
                WHERE s.login_role = 'USER' AND
                """ + REPORT_USERS;
            default -> throw invalid();
        };
        return AdminUsers.rows(db, """
            WITH events AS (
            """ + events + """
            ), counts AS (
                SELECT extract(month FROM happened_at AT TIME ZONE INTERVAL '+07:00')::int AS month,
                    count(DISTINCT user_id) AS count
                FROM events WHERE happened_at >= ? AND happened_at < ?
                GROUP BY 1
            )
            SELECT month, coalesce(count, 0) AS count
            FROM generate_series(1, 12) AS months(month) LEFT JOIN counts USING (month)
            ORDER BY month
            """, bounds.start(), bounds.endExclusive()).put("year", year);
    }

    static ObjectNode dashboard(Connection db, YearMonth month) throws SQLException {
        var start = month.atDay(1).atStartOfDay().atOffset(VIETNAM);
        var end = month.plusMonths(1).atDay(1).atStartOfDay().atOffset(VIETNAM);
        var result = AdminUsers.rows(db, """
            WITH eligible AS (SELECT u.user_id, u.created_at FROM users u WHERE
            """ + REPORT_USERS + """
            ), bounds AS (SELECT ?::timestamptz AS start_at, ?::timestamptz AS end_at)
            SELECT (SELECT count(*) FROM eligible) AS total_users,
                (SELECT count(*) FROM eligible, bounds WHERE created_at >= start_at AND created_at < end_at) AS new_users,
                (SELECT count(DISTINCT s.user_id) FROM user_sessions s JOIN eligible USING (user_id), bounds
                    WHERE s.login_role = 'USER' AND s.started_at >= start_at AND s.started_at < end_at) AS active_users,
                (SELECT count(*) FROM chat_groups) AS groups,
                (SELECT count(*) FROM chat_groups, bounds WHERE created_at >= start_at AND created_at < end_at) AS new_groups,
                (SELECT count(*) FROM spam_reports WHERE status = 'OPEN') AS pending_reports
            """, start, end);
        var summary = (ObjectNode) result.path("items").get(0);
        summary.set("recentUsers", AdminUsers.rows(db, "SELECT " + USER_COLUMNS + """
            , a.last_activity_at FROM users u JOIN (
                SELECT user_id, max(happened_at) AS last_activity_at
                FROM (
                    SELECT user_id, started_at AS happened_at FROM user_sessions WHERE login_role = 'USER'
                    UNION ALL
                    SELECT sender_id, created_at FROM messages WHERE message_type = 'TEXT'
                ) events GROUP BY user_id
            ) a USING (user_id) WHERE
            """ + REPORT_USERS + " ORDER BY a.last_activity_at DESC, u.user_id ASC LIMIT 4").path("items"));
        summary.set("newUsers", AdminUsers.rows(db, "SELECT " + USER_COLUMNS + " " + """
            FROM users u WHERE
            """ + REPORT_USERS + """
            AND u.created_at >= ? AND u.created_at < ?
            ORDER BY u.created_at DESC, u.user_id ASC LIMIT 4
            """, start, end).path("items"));
        return summary;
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
