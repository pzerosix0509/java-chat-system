package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.MessageDao;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Transaction boundary for direct chat. Returning from send means commit succeeded. */
public final class ChatService {
    private final DbUtil db;
    private final MessageDao messages = new MessageDao();

    public ChatService(DbUtil db) { this.db = db; }
    public record Sent(MessageDao.Row message, long recipient) { }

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
            long other = messages.peer(connection, conversation, actor);
            messages.authorize(connection, actor, session, other);
            messages.membership(connection, conversation, actor, other);
            return null;
        });
    }

    public Sent send(long actor, UUID session, long conversation, String id, String text) throws SQLException {
        validateMessage(id, text);
        return db.inTransaction(connection -> {
            long other = messages.peer(connection, conversation, actor);
            messages.authorize(connection, actor, session, other);
            messages.membership(connection, conversation, actor, other);
            return new Sent(messages.save(connection, conversation, actor, id, text), other);
        });
    }

    public List<MessageDao.Row> history(long actor, UUID session, long conversation, Long cursor,
                                       int limit, boolean forward) throws SQLException {
        if (limit < 1 || limit > 100 || (cursor != null && cursor <= 0)) {
            throw new IllegalArgumentException("Invalid page");
        }
        return db.inTransaction(connection -> {
            long other = messages.peer(connection, conversation, actor);
            messages.authorize(connection, actor, session, other);
            messages.membership(connection, conversation, actor, other);
            return messages.history(connection, conversation, cursor, limit, forward);
        });
    }
}
