package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.GroupDao;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/** Server-side group membership service with transaction boundaries. */
public final class GroupService {
    private final DbUtil database;
    private final GroupDao groups;

    public GroupService(DbUtil database) {
        this(database, new GroupDao());
    }

    public GroupService(DbUtil database, GroupDao groups) {
        this.database = Objects.requireNonNull(database, "database");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    public long create(long creatorId, String name, List<String> usernames) throws SQLException {
        return database.inTransaction(connection -> groups.create(connection, creatorId, name, usernames));
    }

    public List<GroupDao.GroupRow> list(long userId) throws SQLException {
        try (var connection = database.getConnection()) { return groups.list(connection, userId); }
    }

    public List<GroupDao.MemberRow> members(long userId, long conversationId) throws SQLException {
        try (var connection = database.getConnection()) { return groups.members(connection, userId, conversationId); }
    }

    public void rename(long actorId, long conversationId, String name) throws SQLException {
        database.inTransaction(connection -> { groups.rename(connection, actorId, conversationId, name); return null; });
    }

    public void addMember(long actorId, long conversationId, long memberId) throws SQLException {
        database.inTransaction(connection -> { groups.addMember(connection, actorId, conversationId, memberId); return null; });
    }

    public long activeUserId(String username) throws SQLException {
        try (var connection = database.getConnection()) { return groups.activeUserId(connection, username); }
    }

    public void promote(long actorId, long conversationId, long memberId) throws SQLException {
        database.inTransaction(connection -> { groups.promote(connection, actorId, conversationId, memberId); return null; });
    }

    public void remove(long actorId, long conversationId, long memberId) throws SQLException {
        database.inTransaction(connection -> { groups.remove(connection, actorId, conversationId, memberId); return null; });
    }

    public void leave(long userId, long conversationId) throws SQLException {
        database.inTransaction(connection -> { groups.leave(connection, userId, conversationId); return null; });
    }
}
