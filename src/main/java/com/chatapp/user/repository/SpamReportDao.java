package com.chatapp.user.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Optional;

/** JDBC operations for user-submitted spam reports. */
public final class SpamReportDao {
    public record CreatedReport(long reportId) {}

    public CreatedReport create(Connection connection, long reporterId, long reportedUserId, Long messageId, String reason, String details)
            throws SQLException {
        if (connection == null) throw new IllegalArgumentException("connection must not be null");
        if (reporterId <= 0 || reportedUserId <= 0) throw new IllegalArgumentException("invalid user id");
        if (reporterId == reportedUserId) throw new IllegalArgumentException("Bạn không thể tự báo cáo chính mình.");
        if (!activeUser(connection, reporterId) || !activeUser(connection, reportedUserId)) {
            throw new IllegalArgumentException("Người dùng không hợp lệ hoặc không còn hoạt động.");
        }
        if (messageId != null && messageId > 0 && !messageVisibleTo(connection, messageId, reporterId, reportedUserId)) {
            throw new IllegalArgumentException("Tin nhắn không hợp lệ hoặc không thuộc hội thoại của bạn.");
        }

        String normalizedReason = normalize(reason, 120, "SPAM");
        String normalizedDetails = details == null || details.isBlank() ? null : details.strip();
        if (normalizedDetails != null && normalizedDetails.length() > 4000) {
            normalizedDetails = normalizedDetails.substring(0, 4000);
        }

        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO spam_reports (reporter_id, reported_user_id, message_id, reason, details, status)
                VALUES (?, ?, ?, ?, ?, 'OPEN')
                RETURNING report_id
                """)) {
            statement.setLong(1, reporterId);
            statement.setLong(2, reportedUserId);
            if (messageId == null || messageId <= 0) statement.setNull(3, Types.BIGINT); else statement.setLong(3, messageId);
            statement.setString(4, normalizedReason);
            if (normalizedDetails == null) statement.setNull(5, Types.LONGVARCHAR); else statement.setString(5, normalizedDetails);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) throw new SQLException("No report id returned");
                return new CreatedReport(rs.getLong(1));
            }
        }
    }

    public Optional<Long> findActiveUserIdByUsername(Connection connection, String username) throws SQLException {
        if (connection == null) throw new IllegalArgumentException("connection must not be null");
        if (username == null || username.isBlank()) return Optional.empty();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT user_id FROM users WHERE LOWER(username) = LOWER(?) AND status = 'ACTIVE'
                """)) {
            statement.setString(1, username.strip());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        }
    }

    private static boolean activeUser(Connection connection, long userId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM users WHERE user_id = ? AND status = 'ACTIVE'
                """)) {
            statement.setLong(1, userId);
            try (ResultSet rs = statement.executeQuery()) { return rs.next(); }
        }
    }

    private static boolean messageVisibleTo(Connection connection, long messageId, long reporterId, long reportedUserId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1
                  FROM messages m
                  JOIN conversation_members mr ON mr.conversation_id = m.conversation_id AND mr.user_id = ?
                  JOIN conversation_members mt ON mt.conversation_id = m.conversation_id AND mt.user_id = ?
                 WHERE m.message_id = ?
                   AND m.sender_id = ?
                   AND m.is_deleted = FALSE
                 LIMIT 1
                """)) {
            statement.setLong(1, reporterId);
            statement.setLong(2, reportedUserId);
            statement.setLong(3, messageId);
            statement.setLong(4, reportedUserId);
            try (ResultSet rs = statement.executeQuery()) { return rs.next(); }
        }
    }

    private static String normalize(String value, int max, String fallback) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) v = fallback;
        if (v.length() > max) v = v.substring(0, max);
        return v;
    }
}
