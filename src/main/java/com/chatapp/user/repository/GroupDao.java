package com.chatapp.user.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Transactional persistence for user-created groups. */
public final class GroupDao {
    public record GroupRow(long conversationId, String groupName, String createdAt,
                           int memberCount, long creatorId, String creatorUsername,
                           String role, boolean encrypted) { }

    public record MemberRow(long userId, String username, String fullName,
                            String role, String joinedAt, boolean online) { }

    public long create(Connection connection, long creatorId, String groupName,
                       List<String> memberUsernames) throws SQLException {
        requirePositive(creatorId);
        String name = normalizeName(groupName);
        if (memberUsernames == null || memberUsernames.isEmpty()) {
            throw new IllegalArgumentException("a group needs at least one other member");
        }
        List<String> names = normalizeUsernames(memberUsernames);
        Set<String> unique = new HashSet<>();
        if (!names.stream().allMatch(unique::add)) throw new IllegalArgumentException("duplicate group member");

        List<Long> members = new ArrayList<>();
        for (String username : names) {
            long userId = lookupActiveUserId(connection, username);
            if (userId == creatorId) throw new IllegalArgumentException("creator must not be added twice");
            if (blocked(connection, creatorId, userId)) throw new IllegalArgumentException("blocked member");
            members.add(userId);
        }

        long conversationId;
        try (var statement = connection.prepareStatement("""
                INSERT INTO conversations (conversation_type, created_by)
                VALUES ('GROUP', ?)
                RETURNING conversation_id
                """)) {
            statement.setLong(1, creatorId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("group conversation was not created");
                conversationId = rows.getLong(1);
            }
        }
        try (var statement = connection.prepareStatement("""
                INSERT INTO chat_groups (conversation_id, group_name, created_by)
                VALUES (?, ?, ?)
                """)) {
            statement.setLong(1, conversationId);
            statement.setString(2, name);
            statement.setLong(3, creatorId);
            statement.executeUpdate();
        }
        addMember(connection, conversationId, creatorId, creatorId, "ADMIN");
        for (long member : members) addMember(connection, conversationId, member, creatorId, "MEMBER");
        return conversationId;
    }

    public List<GroupRow> list(Connection connection, long userId) throws SQLException {
        requirePositive(userId);
        List<GroupRow> groups = new ArrayList<>();
        try (var statement = connection.prepareStatement("""
                SELECT g.conversation_id, g.group_name, g.created_at, g.encryption_enabled,
                       mine.member_role, g.created_by, creator.username,
                       (SELECT COUNT(*) FROM conversation_members active
                         WHERE active.conversation_id = g.conversation_id AND active.left_at IS NULL)
                  FROM chat_groups g
                  JOIN conversation_members mine
                    ON mine.conversation_id = g.conversation_id
                   AND mine.user_id = ? AND mine.left_at IS NULL
                  JOIN users creator ON creator.user_id = g.created_by
                 ORDER BY g.updated_at DESC, g.conversation_id DESC
                """)) {
            statement.setLong(1, userId);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) groups.add(new GroupRow(
                        rows.getLong(1), rows.getString(2), rows.getString(3),
                        rows.getInt(8), rows.getLong(6), rows.getString(7),
                        rows.getString(5), rows.getBoolean(4)));
            }
        }
        return List.copyOf(groups);
    }

    public List<MemberRow> members(Connection connection, long actorId, long conversationId) throws SQLException {
        requirePositive(actorId);
        requirePositive(conversationId);
        requireMember(connection, actorId, conversationId);
        List<MemberRow> members = new ArrayList<>();
        try (var statement = connection.prepareStatement("""
                SELECT u.user_id, u.username, u.full_name, m.member_role, m.joined_at,
                       EXISTS (SELECT 1 FROM user_sessions s
                               WHERE s.user_id = u.user_id AND s.ended_at IS NULL)
                  FROM conversation_members m
                  JOIN users u ON u.user_id = m.user_id
                 WHERE m.conversation_id = ? AND m.left_at IS NULL
                 ORDER BY CASE WHEN m.member_role = 'ADMIN' THEN 0 ELSE 1 END,
                          LOWER(u.full_name), LOWER(u.username)
                """)) {
            statement.setLong(1, conversationId);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) members.add(new MemberRow(
                        rows.getLong(1), rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getString(5), rows.getBoolean(6)));
            }
        }
        return List.copyOf(members);
    }

    public void rename(Connection connection, long actorId, long conversationId, String groupName) throws SQLException {
        requireAdmin(connection, actorId, conversationId);
        try (var statement = connection.prepareStatement("""
                UPDATE chat_groups SET group_name = ? WHERE conversation_id = ?
                """)) {
            statement.setString(1, normalizeName(groupName));
            statement.setLong(2, conversationId);
            if (statement.executeUpdate() != 1) throw new IllegalArgumentException("group not found");
        }
    }

    public void addMember(Connection connection, long actorId, long conversationId, long userId) throws SQLException {
        requireAdmin(connection, actorId, conversationId);
        requirePositive(userId);
        if (blocked(connection, actorId, userId)) throw new IllegalArgumentException("blocked member");
        if (!isActiveUser(connection, userId)) throw new IllegalArgumentException("member not found");
        try (var statement = connection.prepareStatement("""
                INSERT INTO conversation_members (conversation_id, user_id, member_role, added_by)
                VALUES (?, ?, 'MEMBER', ?)
                ON CONFLICT (conversation_id, user_id) DO UPDATE
                  SET left_at = NULL, member_role = 'MEMBER', added_by = EXCLUDED.added_by
                  WHERE conversation_members.left_at IS NOT NULL
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            statement.setLong(3, actorId);
            if (statement.executeUpdate()!=1) throw new IllegalArgumentException("already a member");
        }
    }

    public long activeUserId(Connection connection, String username) throws SQLException {
        if (username == null || username.strip().isEmpty()) throw new IllegalArgumentException("username is invalid");
        return lookupActiveUserId(connection, username.strip());
    }

    public void promote(Connection connection, long actorId, long conversationId, long userId) throws SQLException {
        requireAdmin(connection, actorId, conversationId);
        try (var statement = connection.prepareStatement("""
                UPDATE conversation_members SET member_role = 'ADMIN'
                 WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            if (statement.executeUpdate() != 1) throw new IllegalArgumentException("member not found");
        }
    }

    public void remove(Connection connection, long actorId, long conversationId, long userId) throws SQLException {
        requireAdmin(connection, actorId, conversationId);
        if (userId == creatorId(connection, conversationId)) throw new IllegalArgumentException("creator cannot be removed");
        if (isLastAdmin(connection, conversationId, userId)) throw new IllegalArgumentException("last admin cannot be removed");
        leaveMember(connection, conversationId, userId);
    }

    public void leave(Connection connection, long userId, long conversationId) throws SQLException {
        requireMember(connection, userId, conversationId);
        if (userId == creatorId(connection, conversationId)) throw new IllegalArgumentException("creator must transfer ownership first");
        if (isLastAdmin(connection, conversationId, userId)) throw new IllegalArgumentException("last admin cannot leave");
        leaveMember(connection, conversationId, userId);
    }

    private static void leaveMember(Connection connection, long conversationId, long userId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                UPDATE conversation_members SET left_at = CURRENT_TIMESTAMP(6)
                 WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            if (statement.executeUpdate() != 1) throw new IllegalArgumentException("member not found");
        }
    }

    private static void addMember(Connection connection, long conversationId, long userId,
                                  long addedBy, String role) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO conversation_members (conversation_id, user_id, member_role, added_by)
                VALUES (?, ?, ?, ?)
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            statement.setString(3, role);
            statement.setLong(4, addedBy);
            statement.executeUpdate();
        }
    }

    private static void requireAdmin(Connection connection, long userId, long conversationId) throws SQLException {
        requireMember(connection, userId, conversationId);
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM conversation_members
                 WHERE conversation_id = ? AND user_id = ? AND member_role = 'ADMIN' AND left_at IS NULL
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            if (!statement.executeQuery().next()) throw new IllegalArgumentException("admin permission required");
        }
    }

    private static void requireMember(Connection connection, long userId, long conversationId) throws SQLException {
        com.chatapp.server.GroupKeyService.lock(connection, conversationId);
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM conversation_members
                 WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            if (!statement.executeQuery().next()) throw new IllegalArgumentException("group member required");
        }
    }

    private static boolean isLastAdmin(Connection connection, long conversationId, long userId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT COUNT(*) FROM conversation_members
                 WHERE conversation_id = ? AND member_role = 'ADMIN' AND left_at IS NULL
                   AND user_id <> ?
                """)) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            try (var rows = statement.executeQuery()) { return rows.next() && rows.getInt(1) == 0; }
        }
    }

    private static long creatorId(Connection connection, long conversationId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT created_by FROM chat_groups WHERE conversation_id = ?")) {
            statement.setLong(1, conversationId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("group not found");
                return rows.getLong(1);
            }
        }
    }

    private static long lookupActiveUserId(Connection connection, String username) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT user_id FROM users WHERE LOWER(username) = LOWER(?) AND status = 'ACTIVE'")) {
            statement.setString(1, username);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("member not found");
                return rows.getLong(1);
            }
        }
    }

    private static boolean isActiveUser(Connection connection, long userId) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT 1 FROM users WHERE user_id = ? AND status = 'ACTIVE'")) {
            statement.setLong(1, userId);
            return statement.executeQuery().next();
        }
    }

    private static boolean blocked(Connection connection, long first, long second) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM user_blocks
                 WHERE (blocker_id = ? AND blocked_id = ?)
                    OR (blocker_id = ? AND blocked_id = ?)
                """)) {
            statement.setLong(1, first); statement.setLong(2, second);
            statement.setLong(3, second); statement.setLong(4, first);
            return statement.executeQuery().next();
        }
    }

    private static String normalizeName(String value) {
        if (value == null || value.strip().isEmpty() || value.indexOf(0) >= 0 || value.strip().length() > 150) {
            throw new IllegalArgumentException("group name is invalid");
        }
        return value.strip();
    }

    private static List<String> normalizeUsernames(List<String> values) {
        return values.stream().map(value -> {
            if (value == null || value.strip().isEmpty() || value.indexOf(0) >= 0 || value.strip().length() > 50) {
                throw new IllegalArgumentException("username is invalid");
            }
            return value.strip().toLowerCase(Locale.ROOT);
        }).toList();
    }

    private static void requirePositive(long id) {
        if (id <= 0) throw new IllegalArgumentException("id must be positive");
    }
}
