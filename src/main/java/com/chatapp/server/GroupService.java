package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.GroupDao;
import com.chatapp.user.repository.MessageDao;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Membership permission and live session checks share the mutation transaction. */
public final class GroupService {
    private final DbUtil database;
    private final GroupDao groups;

    public GroupService(DbUtil database) { this(database, new GroupDao()); }
    public GroupService(DbUtil database, GroupDao groups) {
        this.database = Objects.requireNonNull(database, "database");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    private <T> T transaction(long actor, UUID session, Long group, DbUtil.SqlWork<T> work) throws SQLException {
        return database.inTransaction(connection -> {
            // Same order as chat/key rotation: group first, then account/session.
            // Recheck after waiting; router authorization may already be stale.
            if (group != null) GroupKeyService.lock(connection, group);
            GroupKeyService.authenticated(connection, actor, session);
            return work.execute(connection);
        });
    }

    public long create(long actor, UUID session, String name, List<String> usernames, boolean encrypted) throws SQLException {
        return transaction(actor, session, null, c -> {
            long id = groups.create(c, actor, name, usernames);
            if (encrypted) {
                for (long member : new MessageDao().activeGroupMembers(c, id)) {
                    if (!GroupKeyService.publicIdentity(c, member).hasNonNull("publicKey"))
                        throw new MessageDao.Rejected("KEY_REQUIRED");
                }
                try (var q = c.prepareStatement("UPDATE chat_groups SET encryption_enabled=TRUE,rotation_pending=TRUE WHERE conversation_id=?")) {
                    q.setLong(1, id); q.executeUpdate();
                }
            }
            return id;
        });
    }

    public List<GroupDao.GroupRow> list(long actor, UUID session) throws SQLException {
        return transaction(actor, session, null, c -> groups.list(c, actor));
    }

    public List<GroupDao.MemberRow> members(long actor, UUID session, long group) throws SQLException {
        return transaction(actor, session, group, c -> groups.members(c, actor, group));
    }

    public void rename(long actor, UUID session, long group, String name) throws SQLException {
        transaction(actor, session, group, c -> { groups.rename(c, actor, group, name); return null; });
    }

    public void addMember(long actor, UUID session, long group, long member) throws SQLException {
        transaction(actor, session, group, c -> {
            groups.addMember(c, actor, group, member);
            if (GroupKeyService.lock(c, group).encrypted() && !GroupKeyService.publicIdentity(c, member).hasNonNull("publicKey"))
                throw new MessageDao.Rejected("KEY_REQUIRED");
            GroupKeyService.membershipChanged(c, group);
            return null;
        });
    }

    public long activeUserId(String username) throws SQLException {
        try (var connection = database.getConnection()) { return groups.activeUserId(connection, username); }
    }

    public void promote(long actor, UUID session, long group, long member) throws SQLException {
        transaction(actor, session, group, c -> { groups.promote(c, actor, group, member); return null; });
    }

    public void remove(long actor, UUID session, long group, long member) throws SQLException {
        transaction(actor, session, group, c -> {
            groups.remove(c, actor, group, member);
            GroupKeyService.membershipChanged(c, group);
            return null;
        });
    }

    public void leave(long actor, UUID session, long group) throws SQLException {
        transaction(actor, session, group, c -> {
            groups.leave(c, actor, group);
            GroupKeyService.membershipChanged(c, group);
            return null;
        });
    }
}
