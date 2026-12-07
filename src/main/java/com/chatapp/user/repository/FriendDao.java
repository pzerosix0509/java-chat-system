package com.chatapp.user.repository;

import com.chatapp.common.constant.FriendRelationship;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** JDBC queries used by the user/friend features. */
public final class FriendDao {
    private static final int MAX_PAGE_SIZE = 50;

    /** A public user row; private account fields are deliberately not selected. */
    public record UserRow(long userId, String username, String fullName, FriendRelationship relationship) {
    }

    /** A page of user search results. Pages are zero-based. */
    public record SearchPage(List<UserRow> users, long total, int page, int pageSize) {
        public SearchPage {
            users = List.copyOf(users);
        }

        public boolean hasNext() {
            return ((long) page * pageSize) + users.size() < total;
        }
    }

    /**
     * Searches active users by username or full name.
     *
     * <p>The requester and users blocked in either direction are omitted. All
     * values, including LIMIT and OFFSET, are bound parameters; user input is
     * never concatenated into the SQL statement.</p>
     */
    public SearchPage searchUsers(
            Connection connection,
            long requesterId,
            String keyword,
            int page,
            int pageSize
    ) throws SQLException {
        if (connection == null) throw new IllegalArgumentException("connection must not be null");
        if (requesterId <= 0) throw new IllegalArgumentException("requesterId must be positive");
        if (keyword == null) throw new IllegalArgumentException("keyword must not be null");
        if (page < 0) throw new IllegalArgumentException("page must not be negative");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be between 1 and " + MAX_PAGE_SIZE);
        }

        String pattern = "%" + escapeLike(keyword.strip()) + "%";
        long offset;
        try {
            offset = Math.multiplyExact((long) page, pageSize);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("page is too large", failure);
        }
        String sql = """
                SELECT u.user_id, u.username, u.full_name, COUNT(*) OVER() AS result_count,
                """ + FriendRequestDao.RELATIONSHIP + """
                    AS relationship
                FROM users u
                CROSS JOIN LATERAL (SELECT actor, LEAST(actor, u.user_id) AS low,
                    GREATEST(actor, u.user_id) AS high FROM (VALUES (?::bigint)) AS viewer(actor)) pair
                """ + FriendRequestDao.RELATIONSHIP_JOINS + """
                WHERE u.status = 'ACTIVE'
                  AND u.user_id <> pair.actor
                  AND (LOWER(u.username) LIKE LOWER(?) ESCAPE '\\'
                       OR LOWER(u.full_name) LIKE LOWER(?) ESCAPE '\\')
                  AND NOT EXISTS (
                      SELECT 1 FROM user_blocks b
                      WHERE b.blocker_id = u.user_id AND b.blocked_id = pair.actor
                  )
                  AND NOT EXISTS (
                      SELECT 1 FROM user_blocks b
                      WHERE b.blocker_id = pair.actor AND b.blocked_id = u.user_id
                  )
                ORDER BY LOWER(u.full_name), LOWER(u.username), u.user_id
                LIMIT ? OFFSET ?
                """;

        List<UserRow> rows = new ArrayList<>(pageSize);
        long total = 0;
        // Fetch one extra row so callers can determine whether another page exists
        // without a second COUNT query. COUNT(*) OVER() still reports the exact total.
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, requesterId);
            statement.setString(2, pattern);
            statement.setString(3, pattern);
            statement.setInt(4, pageSize + 1);
            statement.setLong(5, offset);

            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    total = result.getLong("result_count");
                    if (rows.size() < pageSize) {
                        rows.add(new UserRow(
                                result.getLong("user_id"),
                                result.getString("username"),
                                result.getString("full_name"),
                                FriendRelationship.valueOf(result.getString("relationship"))
                        ));
                    }
                }
            }
        }
        return new SearchPage(rows, total, page, pageSize);
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
