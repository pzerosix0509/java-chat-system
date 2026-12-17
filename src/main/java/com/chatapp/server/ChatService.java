package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.MessageDao;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Transaction boundary for direct and group chat. Returning from send means commit succeeded. */
public final class ChatService {
    private final DbUtil db;
    private final MessageDao messages = new MessageDao();

    public ChatService(DbUtil db) { this.db = db; }
    public record Sent(MessageDao.Row message, List<Long> recipients) {
        public long recipient() { return recipients.isEmpty() ? 0L : recipients.get(0); }
    }

    public static void validateMessage(String id, String text) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}") || text == null
                || text.isBlank() || text.length() > 4000 || text.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Invalid message");
        }
    }

    public long open(long actor, UUID session, long other) throws SQLException {
        return db.inTransaction(connection -> {
            messages.authorize(connection, actor, session, other);
            return messages.open(connection, actor, other);
        });
    }

    public List<MessageDao.Conversation> list(long actor, UUID session, long after, int limit) throws SQLException {
        if (after < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        return db.inTransaction(connection -> messages.list(connection, actor, session, after, limit));
    }

    public void checkAccess(long actor, UUID session, long conversation) throws SQLException {
        db.inTransaction(connection -> {
            authorizeConversation(connection, actor, session, conversation);
            return null;
        });
    }

    public Sent send(long actor, UUID session, long conversation, String id, String text) throws SQLException {
        validateMessage(id, text);
        return db.inTransaction(connection -> {
            String type = authorizeConversation(connection, actor, session, conversation);
            if ("GROUP".equals(type) && GroupKeyService.lock(connection,conversation).encrypted())
                throw new MessageDao.Rejected("ENCRYPTION_REQUIRED");
            var row = messages.save(connection, conversation, actor, id, text);
            if ("GROUP".equals(type)) {
                var recipients = messages.activeGroupMembers(connection, conversation).stream()
                        .filter(userId -> userId != actor).toList();
                return new Sent(row, recipients);
            }
            long other = messages.peer(connection, conversation, actor);
            return new Sent(row, List.of(other));
        });
    }

    public Sent sendEncrypted(long actor,UUID session,long group,String id,byte[] ciphertext,byte[] nonce,String algorithm,int version) throws SQLException {
        validateMessage(id,"encrypted");
        if(ciphertext==null||ciphertext.length<17||ciphertext.length>16016||nonce==null||nonce.length!=12||version<=0
                || !com.chatapp.common.security.GroupCrypto.ALGORITHM.equals(algorithm))throw new IllegalArgumentException("Invalid encrypted message");
        return db.inTransaction(c->{
            if(!"GROUP".equals(authorizeConversation(c,actor,session,group)))throw new MessageDao.Rejected("FORBIDDEN");
            var state=GroupKeyService.lock(c,group);
            if(!state.encrypted())throw new MessageDao.Rejected("NOT_ENCRYPTED");
            if(state.pending())throw new MessageDao.Rejected("ROTATION_PENDING");
            if(state.version()!=version)throw new MessageDao.Rejected("STALE_VERSION");
            long prefix=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(nonce).getInt());
            try(var q=c.prepareStatement("SELECT 1 FROM group_nonce_prefixes WHERE conversation_id=? AND key_version=? AND prefix=? AND user_id=?")){
                q.setLong(1,group);q.setInt(2,version);q.setLong(3,prefix);q.setLong(4,actor);try(var r=q.executeQuery()){if(!r.next())throw new MessageDao.Rejected("INVALID_NONCE");}
            }
            var row=messages.saveEncrypted(c,group,actor,id,ciphertext,nonce,version);
            return new Sent(row,messages.activeGroupMembers(c,group).stream().filter(user->user!=actor).toList());
        });
    }

    public List<MessageDao.Row> history(long actor, UUID session, long conversation, Long cursor,
                                       int limit, boolean forward) throws SQLException {
        if (limit < 1 || limit > 100 || (cursor != null && cursor <= 0)) {
            throw new IllegalArgumentException("Invalid page");
        }
        return db.inTransaction(connection -> {
            authorizeConversation(connection, actor, session, conversation);
            return messages.history(connection, actor, conversation, cursor, limit, forward);
        });
    }

    public static void validateIds(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size()>100 || ids.stream().anyMatch(id -> id == null || id<=0))
            throw new IllegalArgumentException("Select 1 to 100 messages");
    }

    public static void validateSearch(String term, Long conversation, Long before, int limit) {
        if (term == null || term.isBlank() || term.length()>4000 || term.indexOf(0)>=0
                || (conversation != null && conversation<=0) || (before != null && before<=0) || limit<1 || limit>100)
            throw new IllegalArgumentException("Invalid search");
    }

    public void hide(long actor, UUID session, long conversation, List<Long> ids) throws SQLException {
        validateIds(ids);
        db.inTransaction(connection -> {
            long other = messages.peer(connection,conversation,actor);
            messages.authorize(connection,actor,session,other);
            messages.membership(connection,conversation,actor,other);
            messages.hide(connection,actor,conversation,ids);
            return null;
        });
    }

    public void clear(long actor, UUID session, long conversation) throws SQLException {
        db.inTransaction(connection -> {
            long other = messages.peer(connection,conversation,actor);
            messages.authorize(connection,actor,session,other);
            messages.membership(connection,conversation,actor,other);
            messages.clear(connection,actor,conversation);
            return null;
        });
    }

    public List<MessageDao.Row> search(long actor, UUID session, Long conversation, String term,
                                       Long before, int limit) throws SQLException {
        return search(actor, session, conversation, term, before, limit, false);
    }

    public List<MessageDao.Row> search(long actor, UUID session, Long conversation, String term,
                                       Long before, int limit, boolean includeEncrypted) throws SQLException {
        validateSearch(term,conversation,before,limit);
        return db.inTransaction(connection -> {
            if (conversation != null) {
                long other = messages.peer(connection,conversation,actor);
                messages.authorize(connection,actor,session,other);
                messages.membership(connection,conversation,actor,other);
            }
            return messages.search(connection, actor, session, conversation, term, before, limit, includeEncrypted);
        });
    }

    private String authorizeConversation(java.sql.Connection connection, long actor, UUID session, long conversation) throws SQLException {
        String type = messages.conversationType(connection, conversation);
        if ("GROUP".equals(type)) {
            GroupKeyService.lock(connection,conversation);
            messages.authorizeGroup(connection, actor, session, conversation);
            messages.groupMembership(connection, conversation, actor);
            return type;
        }
        long other = messages.peer(connection, conversation, actor);
        messages.authorize(connection, actor, session, other);
        messages.membership(connection, conversation, actor, other);
        return type;
    }
}
