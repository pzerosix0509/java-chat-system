package com.chatapp.server;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.time.LocalDate;
import java.util.Optional;
import com.chatapp.common.dto.UserProfile;
import com.chatapp.common.dto.ProfileUpdate;
import java.sql.Types;

final class AccountRepository {
    record Account(long id, String username, String name, String email, String encoded, String status, boolean hasRole) {}

    static Account find(Connection db, String identifier, String role) throws SQLException {
        String sql = """
            SELECT u.user_id, u.username, u.full_name, u.email, u.password_hash, u.status, EXISTS (
                SELECT 1 FROM user_roles ur JOIN roles r USING (role_id)
                WHERE ur.user_id = u.user_id AND r.role_code = ?
            ) AS has_role FROM users u
            WHERE u.username = ? OR u.email = ? FOR UPDATE OF u
            """;
        try (var query = db.prepareStatement(sql)) {
            query.setString(1, role);
            query.setString(2, identifier);
            query.setString(3, identifier);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                return new Account(rows.getLong("user_id"), rows.getString("username"),
                    rows.getString("full_name"), rows.getString("email"), rows.getString("password_hash"),
                    rows.getString("status"), rows.getBoolean("has_role"));
            }
        }
    }

    static Account create(Connection db, String username, String name, String email, String encoded) throws SQLException {
        String sql = """
            INSERT INTO users(username, full_name, email, password_hash) VALUES (?, ?, ?, ?)
            ON CONFLICT DO NOTHING RETURNING user_id
            """;
        long id;
        try (var insert = db.prepareStatement(sql)) {
            insert.setString(1, username);
            insert.setString(2, name);
            insert.setString(3, email);
            insert.setString(4, encoded);
            try (var rows = insert.executeQuery()) {
                if (!rows.next()) return null;
                id = rows.getLong(1);
            }
        }
        try (var assign = db.prepareStatement("""
                INSERT INTO user_roles(user_id, role_id) SELECT ?, role_id FROM roles WHERE role_code = 'USER'
                """)) {
            assign.setLong(1, id);
            if (assign.executeUpdate() != 1) throw new SQLException("Missing USER role");
        }
        return new Account(id, username, name, email, encoded, "ACTIVE", true);
    }

    static void recordAttempt(Connection db, Account account, String status, String ip) throws SQLException {
        try (var insert = db.prepareStatement("""
                INSERT INTO login_history(user_id, username_snapshot, full_name_snapshot, login_status, ip_address)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            insert.setLong(1, account.id());
            insert.setString(2, account.username());
            insert.setString(3, account.name());
            insert.setString(4, status);
            insert.setString(5, ip);
            insert.executeUpdate();
        }
    }

    static void startSession(Connection db, long userId, UUID key, String role) throws SQLException {
        // The caller owns the users row lock until both updates and the audit entry commit.
        endSessions(db, userId);
        try (var insert = db.prepareStatement("INSERT INTO user_sessions(user_id, session_id, login_role) VALUES (?, ?, ?)")) {
            insert.setLong(1, userId);
            insert.setObject(2, key);
            insert.setString(3, role);
            insert.executeUpdate();
        }
    }

    static void endSessions(Connection db, long userId) throws SQLException {
        try (var end = db.prepareStatement("""
                UPDATE user_sessions SET ended_at = GREATEST(started_at, clock_timestamp())
                WHERE user_id = ? AND ended_at IS NULL
                """)) {
            end.setLong(1, userId);
            end.executeUpdate();
        }
    }

    static String lockPasswordHash(Connection db, long userId) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT password_hash FROM users WHERE user_id = ? AND status = 'ACTIVE' FOR UPDATE
                """)) {
            query.setLong(1, userId);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    static boolean isLiveSession(Connection db, long userId, UUID key) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT 1 FROM user_sessions s
                WHERE s.user_id = ? AND s.session_id = ? AND s.ended_at IS NULL
                  AND s.started_at > statement_timestamp() - INTERVAL '12 hours'
                  AND EXISTS (
                      SELECT 1 FROM user_roles ur JOIN roles r USING (role_id)
                      WHERE ur.user_id = s.user_id AND r.role_code = s.login_role
                  )
                FOR UPDATE OF s
                """)) {
            query.setLong(1, userId);
            query.setObject(2, key);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    static void updatePasswordHash(Connection db, long userId, String hash) throws SQLException {
        try (var update = db.prepareStatement("UPDATE users SET password_hash = ? WHERE user_id = ?")) {
            update.setString(1, hash);
            update.setLong(2, userId);
            if (update.executeUpdate() != 1) throw new SQLException("Account password update missed its row");
        }
    }

    // Keep expiry independent of presence. Verify identity and revoke/touch in one locked update.
    static Long useSession(Connection db, UUID key, boolean logout) throws SQLException {
        String sql = logout ? """
            UPDATE user_sessions SET ended_at = statement_timestamp()
            WHERE session_id = ? AND ended_at IS NULL AND started_at > statement_timestamp() - INTERVAL '12 hours'
            RETURNING user_id
            """ : """
            UPDATE user_sessions s SET last_seen_at = GREATEST(s.last_seen_at, statement_timestamp())
            FROM users u WHERE u.user_id = s.user_id AND u.status = 'ACTIVE' AND s.session_id = ?
            AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING (role_id)
                        WHERE ur.user_id = s.user_id AND r.role_code = s.login_role)
            AND s.ended_at IS NULL AND s.started_at > statement_timestamp() - INTERVAL '12 hours'
            RETURNING s.user_id
            """;
        try (var query = db.prepareStatement(sql)) {
            query.setObject(1, key);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getLong(1) : null;
            }
        }
    }

    static boolean hasUserRole(Connection db, long userId) throws SQLException {
        String sql = """
        SELECT 1
        FROM user_roles ur
        JOIN roles r ON ur.role_id = r.role_id
        WHERE ur.user_id = ?
        AND r.role_code = 'USER'
        """;

        try (PreparedStatement statement = db.prepareStatement(sql)) {
            statement.setLong(1, userId);
            try(ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    static Optional<UserProfile> findProfileByUserId(Connection db, long userId) throws SQLException {
        String sql = """
        SELECT username, full_name, address, birth_date, gender, email
        FROM users
        WHERE user_id = ?
        """;



        try (PreparedStatement statement = db.prepareStatement(sql)) {
            statement.setLong(1, userId);

            try(ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }

                UserProfile profile = new UserProfile(
                    rows.getString("username"),
                    rows.getString("full_name"),
                    rows.getString("address"),
                    rows.getObject("birth_date", LocalDate.class),
                    rows.getString("gender"),
                    rows.getString("email")
                );

                return Optional.of(profile);

            }
        }

    }

    static Optional<UserProfile> updateProfile (Connection db, long userId, ProfileUpdate update) throws SQLException{
        String selectEmailSql = """
        SELECT email
        FROM users
        WHERE user_id = ? AND status = 'ACTIVE'
        FOR UPDATE
        """;

        String oldEmail;
        try (PreparedStatement statement = db.prepareStatement(selectEmailSql)) {
            statement.setLong(1, userId);

            try (ResultSet rows = statement.executeQuery()) {
                if(!rows.next()) {
                    return Optional.empty();
                }

                oldEmail = rows.getString("email");
            }
        }

        String updateSql = """
        UPDATE users
        SET full_name = ?, address = ?, birth_date = ?, gender = ?, email = ?
        WHERE user_id = ?
        """;

        try (PreparedStatement statement = db.prepareStatement(updateSql)) {
            statement.setString(1, update.fullName());
            statement.setString(2, update.address());
            statement.setObject(3, update.birthDate());
            statement.setString(4, update.gender());
            statement.setString(5, update.email());
            statement.setLong(6, userId);
            statement.executeUpdate();
        }

        if (!oldEmail.equals(update.email())) {
        invalidatePendingResetTokens(db, userId);
        }

        return findProfileByUserId(db, userId);
    }

    static void invalidatePendingResetTokens(Connection db, long userId) throws SQLException {
        String sql = """
                UPDATE password_reset_tokens
                SET used_at = statement_timestamp()
                WHERE user_id = ?
                AND used_at IS NULL
                AND expires_at > statement_timestamp()
                """;

        try (PreparedStatement statement = db.prepareStatement(sql)) {
            statement.setLong(1, userId);
            statement.executeUpdate();
        }
    }

    private AccountRepository() {}
}
