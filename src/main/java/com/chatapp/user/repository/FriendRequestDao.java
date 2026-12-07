package com.chatapp.user.repository;

import com.chatapp.common.constant.FriendRelationship;
import com.chatapp.common.constant.RequestStatus;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** PostgreSQL operations for friend requests. Mutation callers own the transaction. */
public class FriendRequestDao {
    public record Incoming(long requestId, long senderId, String username, String fullName,
                           OffsetDateTime createdAt) { }

    // Use the same relationship projection in search and when checking a new request.
    static final String RELATIONSHIP = """
            CASE WHEN f.user_low_id IS NOT NULL THEN 'FRIEND'
                 WHEN fr.sender_id = pair.actor THEN 'OUTGOING'
                 WHEN fr.sender_id IS NOT NULL THEN 'INCOMING'
                 ELSE 'NONE' END
            """;
    static final String RELATIONSHIP_JOINS = """
            LEFT JOIN friendships f ON f.user_low_id = pair.low AND f.user_high_id = pair.high
            LEFT JOIN friend_requests fr ON fr.pending_low_id = pair.low AND fr.pending_high_id = pair.high
            """;

    public FriendRelationship relationship(Connection connection, long actor, long other) throws SQLException {
        try (var query = connection.prepareStatement("SELECT " + RELATIONSHIP
                + " FROM (VALUES (?::bigint, ?::bigint, ?::bigint)) AS pair(actor, low, high) "
                + RELATIONSHIP_JOINS)) {
            query.setLong(1, actor);
            query.setLong(2, Math.min(actor, other));
            query.setLong(3, Math.max(actor, other));
            try (var rows = query.executeQuery()) {
                rows.next();
                return FriendRelationship.valueOf(rows.getString(1));
            }
        }
    }

    public long insertRequest(Connection connection, long sender, long receiver) throws SQLException {
        try (var query = connection.prepareStatement("""
                INSERT INTO friend_requests (sender_id, receiver_id)
                VALUES (?, ?) RETURNING request_id
                """)) {
            query.setLong(1, sender);
            query.setLong(2, receiver);
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    public List<Incoming> listIncoming(Connection connection, long receiver) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT r.request_id, u.user_id, u.username, u.full_name, r.created_at
                FROM friend_requests r JOIN users u ON u.user_id = r.sender_id
                WHERE r.receiver_id = ? AND r.status = 'PENDING' AND u.status = 'ACTIVE'
                  AND NOT EXISTS (
                    SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = r.receiver_id AND b.blocked_id = r.sender_id)
                       OR (b.blocker_id = r.sender_id AND b.blocked_id = r.receiver_id))
                ORDER BY r.created_at DESC, r.request_id DESC
                """)) {
            query.setLong(1, receiver);
            List<Incoming> result = new ArrayList<>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(new Incoming(rows.getLong("request_id"), rows.getLong("user_id"),
                            rows.getString("username"), rows.getString("full_name"),
                            rows.getObject("created_at", OffsetDateTime.class)));
                }
            }
            return List.copyOf(result);
        }
    }

    public boolean lockActiveUsers(Connection connection, long first, long second) throws SQLException {
        return SocialPairDao.lockActiveUsers(connection, first, second);
    }

    public boolean isBlocked(Connection connection, long first, long second) throws SQLException {
        return SocialPairDao.isBlocked(connection, first, second);
    }

    public long senderForReceiver(Connection connection, long requestId, long receiver) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT sender_id FROM friend_requests WHERE request_id = ? AND receiver_id = ?
                """)) {
            query.setLong(1, requestId);
            query.setLong(2, receiver);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    public boolean respond(Connection connection, long requestId, long receiver, RequestStatus status)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                UPDATE friend_requests SET status = ?, responded_at = CURRENT_TIMESTAMP(6)
                WHERE request_id = ? AND receiver_id = ? AND status = 'PENDING'
                """)) {
            query.setString(1, status.name());
            query.setLong(2, requestId);
            query.setLong(3, receiver);
            return query.executeUpdate() == 1;
        }
    }

    public void insertFriendship(Connection connection, long first, long second) throws SQLException {
        try (var query = connection.prepareStatement("""
                INSERT INTO friendships (user_low_id, user_high_id) VALUES (?, ?)
                ON CONFLICT (user_low_id, user_high_id) DO NOTHING
                """)) {
            query.setLong(1, Math.min(first, second));
            query.setLong(2, Math.max(first, second));
            query.executeUpdate();
        }
    }

    public boolean deleteFriendship(Connection connection, long first, long second) throws SQLException {
        return SocialPairDao.deleteFriendship(connection, first, second);
    }
}
