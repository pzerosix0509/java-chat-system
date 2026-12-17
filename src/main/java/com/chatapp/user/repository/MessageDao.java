package com.chatapp.user.repository;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Server-owned JDBC operations; callers must hold one transaction through authorization and commit. */
public final class MessageDao {
    public record Row(long messageId, long conversationId, long senderId,
                      String clientMessageId, String text, Instant createdAt, byte[] ciphertext, byte[] nonce, String algorithm, int keyVersion,
                      String senderUsername) {
        public Row(long messageId, long conversationId, long senderId, String clientMessageId, String text,
                   Instant createdAt, byte[] ciphertext, byte[] nonce, String algorithm, int keyVersion) {
            this(messageId, conversationId, senderId, clientMessageId, text, createdAt, ciphertext, nonce,
                    algorithm, keyVersion, null);
        }
        public Row(long messageId,long conversationId,long senderId,String clientMessageId,String text,Instant createdAt) {
            this(messageId,conversationId,senderId,clientMessageId,text,createdAt,null,null,null,0);
        }
    }

    public static final class Rejected extends SQLException {
        public final String code;
        public Rejected(String code) { super(code); this.code = code; }
    }

    private static Rejected forbidden() { return new Rejected("FORBIDDEN"); }

    public void authorize(Connection db, long actor, UUID session, long other) throws SQLException {
        if (actor == other || actor <= 0 || other <= 0) throw forbidden();
        if (!SocialPairDao.lockActiveUsers(db, actor, other)) throw forbidden();
        requireActiveSession(db, actor, session);
        try (var query = db.prepareStatement("""
                SELECT count(*) FROM user_roles ur JOIN roles r USING(role_id)
                WHERE ur.user_id IN (?,?) AND r.role_code='USER'
                """)) {
            query.setLong(1, actor);
            query.setLong(2, other);
            try (var rows = query.executeQuery()) {
                rows.next();
                if (rows.getInt(1) != 2) throw forbidden();
            }
        }
        if (SocialPairDao.isBlocked(db, actor, other)) throw new Rejected("BLOCKED");
    }

    public String conversationType(Connection db, long conversationId) throws SQLException {
        try (var query = db.prepareStatement("SELECT conversation_type FROM conversations WHERE conversation_id=?")) {
            query.setLong(1, conversationId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw forbidden();
                return rows.getString(1);
            }
        }
    }

    public void authorizeGroup(Connection db, long actor, UUID session, long conversationId) throws SQLException {
        if (actor <= 0 || conversationId <= 0) throw forbidden();
        try (var query = db.prepareStatement("SELECT status FROM users WHERE user_id=? FOR UPDATE")) {
            query.setLong(1, actor);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || !"ACTIVE".equals(rows.getString(1))) throw forbidden();
            }
        }
        requireActiveSession(db, actor, session);
        try (var query = db.prepareStatement("""
                SELECT 1 FROM user_roles ur JOIN roles r USING(role_id)
                WHERE ur.user_id=? AND r.role_code='USER'
                """)) {
            query.setLong(1, actor);
            try (var rows = query.executeQuery()) { if (!rows.next()) throw forbidden(); }
        }
        try (var query = db.prepareStatement("SELECT 1 FROM chat_groups WHERE conversation_id=?")) {
            query.setLong(1, conversationId);
            try (var rows = query.executeQuery()) { if (!rows.next()) throw forbidden(); }
        }
    }

    public void groupMembership(Connection db, long conversationId, long actor) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT left_at FROM conversation_members
                 WHERE conversation_id=? AND user_id=? FOR UPDATE
                """)) {
            query.setLong(1, conversationId);
            query.setLong(2, actor);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getObject(1) != null) throw forbidden();
            }
        }
    }

    public List<Long> activeGroupMembers(Connection db, long conversationId) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT user_id FROM conversation_members
                 WHERE conversation_id=? AND left_at IS NULL ORDER BY user_id
                """)) {
            query.setLong(1, conversationId);
            var ids = new ArrayList<Long>();
            try (var rows = query.executeQuery()) { while (rows.next()) ids.add(rows.getLong(1)); }
            return ids;
        }
    }

    private static void requireActiveSession(Connection db, long actor, UUID session) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT 1 FROM user_sessions WHERE session_id=? AND user_id=? AND login_role='USER'
                  AND ended_at IS NULL AND started_at > statement_timestamp()-interval '12 hours' FOR UPDATE
                """)) {
            query.setObject(1, session);
            query.setLong(2, actor);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new Rejected("INVALID_SESSION");
            }
        }
    }

    public long peer(Connection db, long conversation, long actor) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT user_low_id,user_high_id FROM direct_conversations
                WHERE conversation_id=? AND ? IN (user_low_id,user_high_id)
                """)) {
            query.setLong(1, conversation);
            query.setLong(2, actor);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw forbidden();
                return rows.getLong(1) == actor ? rows.getLong(2) : rows.getLong(1);
            }
        }
    }

    public void membership(Connection db, long conversation, long actor, long other) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT user_id,left_at FROM conversation_members
                WHERE conversation_id=? AND user_id IN (?,?) ORDER BY user_id FOR UPDATE
                """)) {
            query.setLong(1, conversation);
            query.setLong(2, actor);
            query.setLong(3, other);
            int count = 0;
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    if (rows.getObject(2) != null) throw forbidden();
                    count++;
                }
            }
            if (count != 2) throw forbidden();
        }
    }

    public long open(Connection db, long actor, long other) throws SQLException {
        long low = Math.min(actor, other);
        long high = Math.max(actor, other);
        try (var query = db.prepareStatement(
                "SELECT conversation_id FROM direct_conversations WHERE user_low_id=? AND user_high_id=?")) {
            query.setLong(1, low);
            query.setLong(2, high);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    long id = rows.getLong(1);
                    membership(db, id, actor, other);
                    return id;
                }
            }
        }
        long id;
        try (var query = db.prepareStatement("""
                INSERT INTO conversations(conversation_type,created_by) VALUES ('DIRECT',?) RETURNING conversation_id
                """)) {
            query.setLong(1, actor);
            try (var rows = query.executeQuery()) { rows.next(); id = rows.getLong(1); }
        }
        try (var query = db.prepareStatement(
                "INSERT INTO direct_conversations(conversation_id,user_low_id,user_high_id) VALUES (?,?,?)")) {
            query.setLong(1, id);
            query.setLong(2, low);
            query.setLong(3, high);
            query.executeUpdate();
        }
        try (var query = db.prepareStatement("""
                INSERT INTO conversation_members(conversation_id,user_id,added_by) VALUES (?,?,?),(?,?,?)
                """)) {
            query.setLong(1, id);
            query.setLong(2, low);
            query.setLong(3, actor);
            query.setLong(4, id);
            query.setLong(5, high);
            query.setLong(6, actor);
            query.executeUpdate();
        }
        return id;
    }

    public record Conversation(long conversationId, long peerId, String username) {}

    private static final String ACCESSIBLE_CONVERSATIONS = """
            SELECT d.conversation_id, u.user_id, u.username
            FROM direct_conversations d
            JOIN users u ON u.user_id=CASE WHEN d.user_low_id=? THEN d.user_high_id ELSE d.user_low_id END
            JOIN users a ON a.user_id=? AND a.status='ACTIVE'
            JOIN conversation_members mine ON mine.conversation_id=d.conversation_id AND mine.user_id=a.user_id AND mine.left_at IS NULL
            JOIN conversation_members theirs ON theirs.conversation_id=d.conversation_id AND theirs.user_id=u.user_id AND theirs.left_at IS NULL
            WHERE ? IN (d.user_low_id,d.user_high_id) AND d.conversation_id>? AND u.status='ACTIVE'
              AND EXISTS (SELECT 1 FROM user_sessions s WHERE s.session_id=? AND s.user_id=a.user_id AND s.login_role='USER'
                          AND s.ended_at IS NULL AND s.started_at>statement_timestamp()-interval '12 hours')
              AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING(role_id) WHERE ur.user_id=a.user_id AND r.role_code='USER')
              AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING(role_id) WHERE ur.user_id=u.user_id AND r.role_code='USER')
              AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE (b.blocker_id=a.user_id AND b.blocked_id=u.user_id)
                              OR (b.blocker_id=u.user_id AND b.blocked_id=a.user_id))
            ORDER BY d.conversation_id LIMIT ?
            """;

    public List<Conversation> list(Connection db, long actor, UUID session, long after, int limit) throws SQLException {
        try (var q = db.prepareStatement(ACCESSIBLE_CONVERSATIONS)) {
            q.setLong(1, actor);
            q.setLong(2, actor);
            q.setLong(3, actor);
            q.setLong(4, after);
            q.setObject(5, session);
            q.setInt(6, limit);
            var rows = new ArrayList<Conversation>();
            try (var r = q.executeQuery()) {
                while (r.next()) rows.add(new Conversation(r.getLong(1), r.getLong(2), r.getString(3)));
            }
            return rows;
        }
    }

    private static final String SENDER_USERNAME =
            "(SELECT username FROM users WHERE user_id = m.sender_id) AS sender_username";

    private Row read(ResultSet rows) throws SQLException {
        return new Row(rows.getLong("message_id"), rows.getLong("conversation_id"), rows.getLong("sender_id"),
                rows.getString("client_message_id"), rows.getString("body_text"), rows.getTimestamp("created_at").toInstant(),
                rows.getBytes("ciphertext"), rows.getBytes("nonce"), rows.getString("encryption_algorithm"),
                rows.getInt("key_version"), rows.getString("sender_username"));
    }

    public Row save(Connection db, long conversation, long actor, String clientId, String text) throws SQLException {
        try (var query = db.prepareStatement("SELECT m.*, " + SENDER_USERNAME
                + " FROM messages m WHERE sender_id=? AND client_message_id=?")) {
            query.setLong(1, actor);
            query.setString(2, clientId);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    Row old = read(rows);
                    if (old.conversationId() != conversation || !Objects.equals(old.text(), text)) {
                        throw new Rejected("IDEMPOTENCY_CONFLICT");
                    }
                    return old;
                }
            }
        }
        // Pair locks serialize commits. Do not use transaction-start NOW(): a waiting transaction
        // could otherwise commit behind an already returned cursor with an older timestamp.
        try (var query = db.prepareStatement("""
                INSERT INTO messages AS m(conversation_id,sender_id,client_message_id,body_text,created_at)
                VALUES (?,?,?,?,GREATEST(clock_timestamp(),(SELECT max(created_at) FROM messages WHERE conversation_id=?),
                    (SELECT max(cleared_at)+interval '1 microsecond' FROM conversation_clear_markers WHERE conversation_id=?)))
                RETURNING m.*,
                """ + SENDER_USERNAME)) {
            query.setLong(1, conversation);
            query.setLong(2, actor);
            query.setString(3, clientId);
            query.setString(4, text);
            query.setLong(5, conversation);
            query.setLong(6, conversation);
            try (var rows = query.executeQuery()) { rows.next(); return read(rows); }
        }
    }

    public Row saveEncrypted(Connection db,long group,long actor,String clientId,byte[] ciphertext,byte[] nonce,int version) throws SQLException {
        try(var q=db.prepareStatement("SELECT m.*, " + SENDER_USERNAME
                + " FROM messages m WHERE sender_id=? AND client_message_id=?")){
            q.setLong(1,actor);q.setString(2,clientId);try(var r=q.executeQuery()){if(r.next()){
                Row old=read(r);if(old.conversationId()!=group||old.keyVersion()!=version||!java.util.Arrays.equals(old.ciphertext(),ciphertext)||!java.util.Arrays.equals(old.nonce(),nonce))throw new Rejected("IDEMPOTENCY_CONFLICT");return old;
            }}
        }
        try(var q=db.prepareStatement("""
            INSERT INTO messages AS m(conversation_id,sender_id,client_message_id,ciphertext,nonce,encryption_algorithm,key_version,created_at)
            VALUES (?,?,?,?,?,'AES-256-GCM-V1',?,GREATEST(clock_timestamp(),(SELECT max(created_at) FROM messages WHERE conversation_id=?)))
            RETURNING m.*,
            """ + SENDER_USERNAME)){
            q.setLong(1,group);q.setLong(2,actor);q.setString(3,clientId);q.setBytes(4,ciphertext);q.setBytes(5,nonce);q.setInt(6,version);q.setLong(7,group);
            try(var r=q.executeQuery()){r.next();return read(r);}
            catch(SQLException e){if("23505".equals(e.getSQLState()))throw new Rejected("NONCE_REUSED");throw e;}
        }
    }

    public List<Row> history(Connection db, long actor, long conversation, Long cursor, int limit, boolean forward) throws SQLException {
        String comparison = forward ? ">" : "<";
        String order = forward ? "ASC" : "DESC";
        if (cursor != null) {
            try (var query = db.prepareStatement("SELECT 1 FROM messages WHERE message_id=? AND conversation_id=?")) {
                query.setLong(1, cursor);
                query.setLong(2, conversation);
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw new Rejected("INVALID_CURSOR");
                }
            }
        }
        String boundary = cursor == null ? "" : " AND (created_at,message_id) " + comparison
                + " (SELECT created_at,message_id FROM messages WHERE message_id=?)";
        try (var query = db.prepareStatement("SELECT m.*, " + SENDER_USERNAME
                + " FROM messages m WHERE conversation_id=? " + visibility() + boundary
                + " ORDER BY created_at " + order + ",message_id " + order + " LIMIT ?")) {
            int position = 1;
            query.setLong(position++, conversation);
            query.setLong(position++, actor);
            query.setLong(position++, actor);
            query.setLong(position++, actor);
            if (cursor != null) query.setLong(position++, cursor);
            query.setInt(position, limit);
            var result = new ArrayList<Row>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.add(read(rows));
            }
            if (!forward) Collections.reverse(result);
            return result;
        }
    }

    private static String visibility() {
        return """
            AND m.deleted_at IS NULL
            AND (m.key_version IS NULL OR EXISTS (SELECT 1 FROM conversation_key_envelopes e
                WHERE e.conversation_id=m.conversation_id AND e.key_version=m.key_version AND e.user_id=?))
            AND NOT EXISTS (SELECT 1 FROM message_hidden_for h WHERE h.message_id=m.message_id AND h.user_id=?)
            AND NOT EXISTS (SELECT 1 FROM conversation_clear_markers c
                WHERE c.conversation_id=m.conversation_id AND c.user_id=? AND m.created_at<=c.cleared_at)
            """;
    }

    public void hide(Connection db, long actor, long conversation, List<Long> ids) throws SQLException {
        // Validate the entire batch before writing; foreign ids roll back the request.
        for (long id : ids) {
            try (var q = db.prepareStatement("SELECT 1 FROM messages WHERE conversation_id=? AND message_id=?")) {
                q.setLong(1, conversation); q.setLong(2, id);
                try (var r = q.executeQuery()) { if (!r.next()) throw forbidden(); }
            }
        }
        try (var q = db.prepareStatement("INSERT INTO message_hidden_for(message_id,user_id) VALUES (?,?) ON CONFLICT DO NOTHING")) {
            for (long id : ids) { q.setLong(1,id); q.setLong(2,actor); q.addBatch(); }
            q.executeBatch();
        }
    }

    public void clear(Connection db, long actor, long conversation) throws SQLException {
        try (var q = db.prepareStatement("""
            INSERT INTO conversation_clear_markers(conversation_id,user_id,cleared_at)
            VALUES (?,?,GREATEST(clock_timestamp(),(SELECT max(created_at) FROM messages WHERE conversation_id=?)))
            ON CONFLICT (conversation_id,user_id) DO UPDATE
            SET cleared_at=GREATEST(conversation_clear_markers.cleared_at,EXCLUDED.cleared_at)
            """)) {
            q.setLong(1,conversation); q.setLong(2,actor); q.setLong(3,conversation); q.executeUpdate();
        }
    }

    /** Literal, case-insensitive substring search, including percent and underscore. */
    public List<Row> search(Connection db, long actor, UUID session, Long conversation,
                            String term, Long before, int limit, boolean includeEncrypted) throws SQLException {
        String allowedGroups = conversation == null ? """
                UNION ALL
                SELECT g.conversation_id FROM chat_groups g
                JOIN conversation_members cm ON cm.conversation_id=g.conversation_id AND cm.left_at IS NULL
                JOIN users u ON u.user_id=cm.user_id AND u.status='ACTIVE'
                WHERE u.user_id=?
                  AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING(role_id)
                              WHERE ur.user_id=u.user_id AND r.role_code='USER')
                  AND EXISTS (SELECT 1 FROM user_sessions s WHERE s.session_id=? AND s.user_id=u.user_id
                              AND s.login_role='USER' AND s.ended_at IS NULL
                              AND s.started_at>statement_timestamp()-interval '12 hours')
                """ : "";
        String sql = "WITH allowed AS (SELECT conversation_id FROM (" + ACCESSIBLE_CONVERSATIONS
                + ") directs " + allowedGroups + ") SELECT m.*, " + SENDER_USERNAME + " FROM messages m "
                + "JOIN allowed a ON a.conversation_id=m.conversation_id WHERE "
                + "(strpos(lower(m.body_text),lower(?))>0"
                + (includeEncrypted && conversation == null ? " OR m.ciphertext IS NOT NULL" : "") + ") "
                + visibility()
                + (conversation == null ? "" : " AND m.conversation_id=?")
                + (before == null ? "" : " AND m.message_id<?") + " ORDER BY m.message_id DESC LIMIT ?";
        try (var q = db.prepareStatement(sql)) {
            q.setLong(1,actor); q.setLong(2,actor); q.setLong(3,actor); q.setLong(4,0);
            q.setObject(5,session); q.setInt(6,Integer.MAX_VALUE);
            int i = 7;
            if (conversation == null) {
                q.setLong(i++, actor);
                q.setObject(i++, session);
            }
            q.setString(i++, term);
            q.setLong(i++, actor);
            q.setLong(i++, actor);
            q.setLong(i++, actor);
            if (conversation != null) q.setLong(i++,conversation);
            if (before != null) q.setLong(i++,before);
            q.setInt(i,limit);
            var result = new ArrayList<Row>();
            try (var r = q.executeQuery()) { while (r.next()) result.add(read(r)); }
            return result;
        }
    }
}
