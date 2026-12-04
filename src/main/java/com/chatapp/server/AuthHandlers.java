package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.password4j.Password;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * AUTH-01 server boundary. Registers the login/register/logout request types on
 * the shared router; all SQL goes through the server-owned connection pool.
 */
public final class AuthHandlers {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,50}");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final String USER_AGENT = "Java Chat System - server";

    private final DbUtil db;
    private final String passwordAlgorithm;

    public AuthHandlers(DbUtil db, String passwordAlgorithm) {
        this.db = db;
        this.passwordAlgorithm = passwordAlgorithm;
    }

    public void register(MessageRouter router) {
        router.register(DomainRequest.AUTH_LOGIN.name(), this::login);
        router.register(DomainRequest.AUTH_REGISTER.name(), this::register);
        router.register(DomainRequest.AUTH_LOGOUT.name(), this::logout);
    }

    private ObjectNode login(ObjectNode payload, MessageRouter.Events events) throws IOException {
        String identifier = text(payload, "identifier");
        String password = text(payload, "password");
        if (identifier.isEmpty() || password.isEmpty()) {
            throw failure("BAD_REQUEST", "Vui lòng nhập tên đăng nhập và mật khẩu.");
        }

        try {
            Optional<Account> found = findAccount(identifier);
            if (found.isEmpty()) {
                throw failure("INVALID_CREDENTIALS", "Tên đăng nhập hoặc mật khẩu không đúng.");
            }
            Account account = found.get();
            if ("LOCKED".equals(account.status())) {
                recordLogin(account, "LOCKED");
                throw failure("ACCOUNT_LOCKED", "Tài khoản này đã bị khóa. Vui lòng liên hệ quản trị viên.");
            }
            if ("DELETED".equals(account.status())) {
                throw failure("ACCOUNT_DELETED", "Tài khoản này đã bị xóa.");
            }
            if (!matches(password, account.passwordHash())) {
                recordLogin(account, "FAILED");
                throw failure("INVALID_CREDENTIALS", "Tên đăng nhập hoặc mật khẩu không đúng.");
            }

            String token = UUID.randomUUID().toString();
            insertSession(token, account.userId());
            recordLogin(account, "SUCCESS");
            return sessionResult(token, account.userId(), account.username(),
                account.fullName(), roleOf(account.userId()));
        } catch (SQLException failure) {
            throw databaseFailure(failure);
        }
    }

    private ObjectNode register(ObjectNode payload, MessageRouter.Events events) throws IOException {
        String fullName = text(payload, "fullName");
        String username = text(payload, "username");
        String email = text(payload, "email");
        String password = text(payload, "password");

        if (fullName.length() < 2 || fullName.length() > 150) {
            throw failure("BAD_REQUEST", "Họ tên phải có từ 2 đến 150 ký tự.");
        }
        if (!USERNAME.matcher(username).matches()) {
            throw failure("BAD_REQUEST", "Tên đăng nhập dùng 3-50 ký tự: chữ, số hoặc dấu gạch dưới.");
        }
        if (!EMAIL.matcher(email).matches()) {
            throw failure("BAD_REQUEST", "Email không hợp lệ.");
        }
        if (password.length() < 8) {
            throw failure("BAD_REQUEST", "Mật khẩu phải có ít nhất 8 ký tự.");
        }

        try {
            if (exists("SELECT 1 FROM users WHERE LOWER(username) = LOWER(?) LIMIT 1", username)) {
                throw failure("DUPLICATE", "Tên đăng nhập đã tồn tại.");
            }
            if (exists("SELECT 1 FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", email)) {
                throw failure("DUPLICATE", "Email đã được sử dụng.");
            }

            String hash = hashPassword(password);
            long userId = db.inTransaction(connection -> insertUser(connection, fullName, username, email, hash));
            String token = UUID.randomUUID().toString();
            insertSession(token, userId);
            recordLogin(userId, username, fullName, "SUCCESS");
            return sessionResult(token, userId, username, fullName, "USER");
        } catch (SQLException failure) {
            if ("23505".equals(failure.getSQLState())) {
                throw failure("DUPLICATE", "Tên đăng nhập hoặc email đã tồn tại.");
            }
            throw databaseFailure(failure);
        }
    }

    private ObjectNode logout(ObjectNode payload, MessageRouter.Events events) throws IOException {
        String token = text(payload, "sessionToken");
        if (token.isEmpty()) {
            throw failure("BAD_REQUEST", "Phiên đăng nhập không hợp lệ.");
        }
        try {
            UUID.fromString(token);
        } catch (IllegalArgumentException invalid) {
            throw failure("BAD_REQUEST", "Phiên đăng nhập không hợp lệ.");
        }
        String sql = "UPDATE user_sessions SET ended_at = CURRENT_TIMESTAMP "
            + "WHERE session_id = ?::uuid AND ended_at IS NULL";
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, token);
            statement.executeUpdate();
            return Protocol.object();
        } catch (SQLException failure) {
            throw databaseFailure(failure);
        }
    }

    private Optional<Account> findAccount(String identifier) throws SQLException {
        String sql = "SELECT user_id, username, full_name, password_hash, status FROM users "
            + "WHERE LOWER(username) = LOWER(?) OR LOWER(email) = LOWER(?) LIMIT 1";
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, identifier);
            statement.setString(2, identifier);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return Optional.empty();
                return Optional.of(new Account(
                    result.getLong("user_id"),
                    result.getString("username"),
                    result.getString("full_name"),
                    result.getString("password_hash"),
                    result.getString("status")
                ));
            }
        }
    }

    private boolean exists(String sql, String value) throws SQLException {
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private long insertUser(Connection connection, String fullName,
                            String username, String email, String hash) throws SQLException {
        String insertUser = "INSERT INTO users(username, full_name, email, password_hash, status) "
            + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING user_id";
        long userId;
        try (PreparedStatement statement = connection.prepareStatement(insertUser)) {
            statement.setString(1, username);
            statement.setString(2, fullName);
            statement.setString(3, email);
            statement.setString(4, hash);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("INSERT users returned no user_id");
                userId = result.getLong(1);
            }
        }
        try (PreparedStatement role = connection.prepareStatement(
                "SELECT role_id FROM roles WHERE role_code = 'USER'");
             ResultSet result = role.executeQuery()) {
            if (!result.next()) throw new SQLException("Role USER is missing from the database");
            try (PreparedStatement assign = connection.prepareStatement(
                    "INSERT INTO user_roles(user_id, role_id) VALUES (?, ?)")) {
                assign.setLong(1, userId);
                assign.setShort(2, result.getShort("role_id"));
                assign.executeUpdate();
            }
        }
        return userId;
    }

    private void insertSession(String token, long userId) throws SQLException {
        String sql = "INSERT INTO user_sessions(session_id, user_id, device_info) "
            + "VALUES (?::uuid, ?, ?)";
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, token);
            statement.setLong(2, userId);
            statement.setString(3, USER_AGENT);
            statement.executeUpdate();
        }
    }

    private void recordLogin(Account account, String status) throws SQLException {
        recordLogin(account.userId(), account.username(), account.fullName(), status);
    }

    private void recordLogin(long userId, String username, String fullName, String status)
            throws SQLException {
        String sql = "INSERT INTO login_history("
            + "user_id, username_snapshot, full_name_snapshot, login_status, user_agent) "
            + "VALUES (?, ?, ?, ?, ?)";
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId);
            statement.setString(2, username);
            statement.setString(3, fullName);
            statement.setString(4, status);
            statement.setString(5, USER_AGENT);
            statement.executeUpdate();
        }
    }

    private String roleOf(long userId) throws SQLException {
        String sql = "SELECT r.role_code FROM user_roles ur "
            + "JOIN roles r ON r.role_id = ur.role_id "
            + "WHERE ur.user_id = ? ORDER BY r.role_id DESC LIMIT 1";
        try (Connection connection = db.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : "USER";
            }
        }
    }

    private ObjectNode sessionResult(String token, long userId, String username,
                                     String fullName, String role) {
        ObjectNode result = Protocol.object();
        result.put("sessionToken", token);
        result.put("userId", userId);
        result.put("username", username);
        result.put("fullName", fullName);
        result.put("role", role);
        return result;
    }

    private String hashPassword(String password) {
        return "bcrypt".equals(passwordAlgorithm)
            ? Password.hash(password).withBcrypt().getResult()
            : Password.hash(password).withArgon2().getResult();
    }

    private static boolean matches(String password, String hash) {
        if (hash == null || hash.isBlank()) return false;
        try {
            if (hash.startsWith("$argon2")) return Password.check(password, hash).withArgon2();
            if (hash.startsWith("$2")) return Password.check(password, hash).withBcrypt();
            return false;
        } catch (RuntimeException invalidHash) {
            return false;
        }
    }

    private static String text(ObjectNode payload, String field) {
        var value = payload.path(field);
        return value.isTextual() ? value.asText().trim() : "";
    }

    private static Protocol.Failure failure(String code, String message) {
        return new Protocol.Failure(code, message);
    }

    private static Protocol.Failure databaseFailure(SQLException failure) {
        return new Protocol.Failure("DB_ERROR", "Không thể truy cập cơ sở dữ liệu.");
    }

    private record Account(long userId, String username, String fullName,
                           String passwordHash, String status) {
    }
}
