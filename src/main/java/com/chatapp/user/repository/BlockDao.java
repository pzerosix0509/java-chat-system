package com.chatapp.user.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** JDBC operations for directed user blocks and their social side effects. */
public final class BlockDao {
    public record BlockedUser(long userId, String username, String fullName) {
    }

    public enum BlockResult {
        ADDED,
        ALREADY_BLOCKED,
        TARGET_NOT_FOUND
    }

    public BlockResult addBlock(Connection connection, long blockerId, long blockedId) throws SQLException {
        validateIds(blockerId, blockedId);
        lockUsers(connection, blockerId, blockedId);

        if (!activeUser(connection, blockerId) || !activeUser(connection, blockedId)) {
            return BlockResult.TARGET_NOT_FOUND;
        }

        boolean inserted;
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO user_blocks (blocker_id, blocked_id)
                VALUES (?, ?)
                ON CONFLICT (blocker_id, blocked_id) DO NOTHING
                """)) {
            statement.setLong(1, blockerId);
            statement.setLong(2, blockedId);
            inserted = statement.executeUpdate() == 1;
        }

        // Blocking is also the point at which the relationship becomes invalid.
        try (PreparedStatement statement = connection.prepareStatement("""
                DELETE FROM friendships
                WHERE user_low_id = LEAST(?, ?)
                  AND user_high_id = GREATEST(?, ?)
                """)) {
            statement.setLong(1, blockerId);
            statement.setLong(2, blockedId);
            statement.setLong(3, blockerId);
            statement.setLong(4, blockedId);
            statement.executeUpdate();
        }

        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE friend_requests
                   SET status = 'CANCELLED', responded_at = CURRENT_TIMESTAMP(6)
                 WHERE status = 'PENDING'
                   AND ((sender_id = ? AND receiver_id = ?)
                     OR (sender_id = ? AND receiver_id = ?))
                """)) {
            statement.setLong(1, blockerId);
            statement.setLong(2, blockedId);
            statement.setLong(3, blockedId);
            statement.setLong(4, blockerId);
            statement.executeUpdate();
        }

        return inserted ? BlockResult.ADDED : BlockResult.ALREADY_BLOCKED;
    }

    public BlockResult block(Connection connection, long blockerId, long blockedId) throws SQLException {
        return addBlock(connection, blockerId, blockedId);
    }

    public boolean removeBlock(Connection connection, long blockerId, long blockedId) throws SQLException {
        validateIds(blockerId, blockedId);
        lockUsers(connection, blockerId, blockedId);
        if (!activeUser(connection, blockerId)) return false;

        try (PreparedStatement statement = connection.prepareStatement("""
                DELETE FROM user_blocks
                 WHERE blocker_id = ? AND blocked_id = ?
                """)) {
            statement.setLong(1, blockerId);
            statement.setLong(2, blockedId);
            return statement.executeUpdate() == 1;
        }
    }

    public boolean unblock(Connection connection, long blockerId, long blockedId) throws SQLException {
        return removeBlock(connection, blockerId, blockedId);
    }

    /** Returns only users blocked by blockerId; incoming blocks are never selected. */
    public List<BlockedUser> listBlocked(Connection connection, long blockerId) throws SQLException {
        if (connection == null) throw new IllegalArgumentException("connection must not be null");
        if (blockerId <= 0) throw new IllegalArgumentException("blockerId must be positive");

        String sql = """
                SELECT u.user_id, u.username, u.full_name
                  FROM user_blocks b
                  JOIN users u ON u.user_id = b.blocked_id
                 WHERE b.blocker_id = ?
                   AND u.status = 'ACTIVE'
                 ORDER BY LOWER(u.full_name), LOWER(u.username), u.user_id
                """;
        List<BlockedUser> users = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, blockerId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    users.add(new BlockedUser(
                            result.getLong("user_id"),
                            result.getString("username"),
                            result.getString("full_name")));
                }
            }
        }
        return List.copyOf(users);
    }

    private static void lockUsers(Connection connection, long firstId, long secondId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT user_id
                  FROM users
                 WHERE user_id IN (?, ?)
                 ORDER BY user_id
                 FOR UPDATE
                """)) {
            statement.setLong(1, firstId);
            statement.setLong(2, secondId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    // Consuming the result holds both rows until the transaction ends.
                }
            }
        }
    }

    private static boolean activeUser(Connection connection, long userId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM users WHERE user_id = ? AND status = 'ACTIVE'")) {
            statement.setLong(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void validateIds(long blockerId, long blockedId) {
        if (blockerId <= 0 || blockedId <= 0) {
            throw new IllegalArgumentException("user ids must be positive");
        }
        if (blockerId == blockedId) {
            throw new IllegalArgumentException("a user cannot block themself");
        }
    }
}
