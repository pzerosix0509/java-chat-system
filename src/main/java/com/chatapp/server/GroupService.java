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

    public long create(long creatorId, String name, List<String> usernames, boolean encrypted) throws SQLException {
        if (!encrypted) return create(creatorId,name,usernames);
        return database.inTransaction(c -> {
            long id=groups.create(c,creatorId,name,usernames);
            for(long member:new com.chatapp.user.repository.MessageDao().activeGroupMembers(c,id)) {
                if(!GroupKeyService.publicIdentity(c,member).hasNonNull("publicKey"))throw new com.chatapp.user.repository.MessageDao.Rejected("KEY_REQUIRED");
            }
            try(var q=c.prepareStatement("UPDATE chat_groups SET encryption_enabled=TRUE,rotation_pending=TRUE WHERE conversation_id=?")){q.setLong(1,id);q.executeUpdate();}
            return id;
        });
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
        database.inTransaction(connection -> { groups.addMember(connection, actorId, conversationId, memberId);
            if(GroupKeyService.lock(connection,conversationId).encrypted() && !GroupKeyService.publicIdentity(connection,memberId).hasNonNull("publicKey"))
                throw new com.chatapp.user.repository.MessageDao.Rejected("KEY_REQUIRED");
            GroupKeyService.membershipChanged(connection,conversationId); return null; });
    }

    public long activeUserId(String username) throws SQLException {
        try (var connection = database.getConnection()) { return groups.activeUserId(connection, username); }
    }

    public void promote(long actorId, long conversationId, long memberId) throws SQLException {
        database.inTransaction(connection -> { groups.promote(connection, actorId, conversationId, memberId); return null; });
    }

    public void remove(long actorId, long conversationId, long memberId) throws SQLException {
        database.inTransaction(connection -> { groups.remove(connection, actorId, conversationId, memberId); GroupKeyService.membershipChanged(connection,conversationId); return null; });
    }

    public void leave(long userId, long conversationId) throws SQLException {
        database.inTransaction(connection -> { groups.leave(connection, userId, conversationId); GroupKeyService.membershipChanged(connection,conversationId); return null; });
    }
}
