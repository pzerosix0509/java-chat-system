package com.chatapp.server;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

final class PasswordResetRepository {
    record Account(long id, String email, String hash) {}
    record Challenge(Account account, String encoded, Instant expiresAt) {}

    static Account findAccount(Connection db, String email, boolean lock) throws SQLException {
        String sql = """
            SELECT u.user_id, u.email, u.password_hash FROM users u
            WHERE u.email = ? AND u.status = 'ACTIVE'
              AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING (role_id)
                          WHERE ur.user_id = u.user_id AND r.role_code = 'USER')
              AND NOT EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING (role_id)
                              WHERE ur.user_id = u.user_id AND r.role_code = 'ADMIN')
            """ + (lock ? " FOR UPDATE OF u" : "");
        try (var query = db.prepareStatement(sql)) {
            query.setString(1, email);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Account(rows.getLong(1), rows.getString(2), rows.getString(3)) : null;
            }
        }
    }

    static String findEmail(Connection db, UUID requestId) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT u.email FROM password_reset_tokens t JOIN users u USING (user_id)
                WHERE t.request_id = ? AND t.used_at IS NULL
                """)) {
            query.setObject(1, requestId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    static Challenge findChallenge(Connection db, Account account, UUID requestId) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT token_hash, expires_at FROM password_reset_tokens
                WHERE request_id = ? AND user_id = ? AND used_at IS NULL FOR UPDATE
                """)) {
            query.setObject(1, requestId);
            query.setLong(2, account.id());
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Challenge(account, rows.getString(1),
                    rows.getObject(2, OffsetDateTime.class).toInstant()) : null;
            }
        }
    }

    static void replace(Connection db, Account account, UUID id, String encoded, Instant now) throws SQLException {
        try (var retire = db.prepareStatement("""
                UPDATE password_reset_tokens SET used_at = GREATEST(created_at, clock_timestamp())
                WHERE user_id = ? AND used_at IS NULL
                """)) {
            retire.setLong(1, account.id());
            retire.executeUpdate();
        }
        try (var insert = db.prepareStatement("""
                INSERT INTO password_reset_tokens(user_id, request_id, token_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            insert.setLong(1, account.id());
            insert.setObject(2, id);
            insert.setString(3, encoded);
            insert.setObject(4, now.atOffset(ZoneOffset.UTC));
            insert.setObject(5, now.plusSeconds(300).atOffset(ZoneOffset.UTC));
            insert.executeUpdate();
        }
    }

    static void consume(Connection db, UUID id) throws SQLException {
        try (var update = db.prepareStatement("""
                UPDATE password_reset_tokens SET used_at = GREATEST(created_at, clock_timestamp())
                WHERE request_id = ? AND used_at IS NULL
                """)) {
            update.setObject(1, id);
            if (update.executeUpdate() != 1) throw new SQLException("Reset claim lost");
        }
    }
}
