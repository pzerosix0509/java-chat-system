package com.chatapp.user.repository;

import java.sql.Connection;
import java.sql.SQLException;

/** Pair checks shared by friendship, block and direct chat transactions. */
public final class SocialPairDao {
    private SocialPairDao() { }

    public static boolean lockActiveUsers(Connection connection, long first, long second) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT status FROM users WHERE user_id IN (?, ?) ORDER BY user_id FOR UPDATE
                """)) {
            query.setLong(1, first);
            query.setLong(2, second);
            try (var rows = query.executeQuery()) {
                int active = 0;
                while (rows.next()) {
                    if ("ACTIVE".equals(rows.getString(1))) active++;
                }
                return active == 2;
            }
        }
    }

    public static boolean isBlocked(Connection connection, long first, long second) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM user_blocks
                WHERE (blocker_id = ? AND blocked_id = ?) OR (blocker_id = ? AND blocked_id = ?)
                """)) {
            query.setLong(1, first);
            query.setLong(2, second);
            query.setLong(3, second);
            query.setLong(4, first);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    static boolean deleteFriendship(Connection connection, long first, long second) throws SQLException {
        try (var query = connection.prepareStatement("""
                DELETE FROM friendships WHERE user_low_id = ? AND user_high_id = ?
                """)) {
            query.setLong(1, Math.min(first, second));
            query.setLong(2, Math.max(first, second));
            return query.executeUpdate() == 1;
        }
    }
}
