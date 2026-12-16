package com.chatapp.server;

import java.time.Duration;
import java.time.Clock;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.user.auth.AuthValidation;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AccountAuthService {
    private static final Logger LOG = LoggerFactory.getLogger(AccountAuthService.class);
    private final DbUtil database;
    private final PasswordHasher passwords;
    // Each Argon2id calculation reserves 64 MiB. Bound concurrent work across TCP clients.
    private final Semaphore passwordWork = new Semaphore(2);

    public AccountAuthService(DbUtil database, PasswordHasher passwords) {
        this.database = database;
        this.passwords = passwords;
    }

    void registerHandlers(MessageRouter router) {
        registerHandlers(router, Duration.ofSeconds(120), Clock.systemUTC());
    }

    ServerSessionManager registerHandlers(MessageRouter router, Duration timeout, Clock clock) {
        var sessions = new ServerSessionManager(this, database, clock, timeout);
        router.secure(sessions);
        var adminUsers = new AdminUsers(database, passwords, sessions);
        adminUsers.register(router);
        AdminSpamReports.register(router, database, adminUsers, sessions);
        GroupAdminDao.register(router, database);
        StatisticsDao.register(router, database, clock);
        router.registerPublic(DomainRequest.AUTH_REGISTER.name(), withPasswordCapacity((payload, peer) ->
            bindResult(sessions, peer, register(payload))));
        router.registerPublic(DomainRequest.AUTH_LOGIN.name(), withPasswordCapacity((payload, peer) ->
            bindResult(sessions, peer, login(payload, peer.remoteIp()))));
        router.registerPublic("AUTH_RESUME", (payload, peer) -> Protocol.object()
            .put("userId", sessions.bind(peer, text(payload, "sessionToken"))));
        router.register("HEARTBEAT", (payload, peer) -> Protocol.object());
        router.registerPublic("PRESENCE_LIST", (payload, peer) -> sessions.onlineFriends(sessions.authorize(peer, false)));
        router.registerPublic("FRIENDS_LIST", (payload, peer) -> sessions.friends(sessions.authorize(peer, false)));
        router.registerPublic(DomainRequest.AUTH_LOGOUT.name(), (payload, events) -> {
            String token = text(payload, "sessionToken");
            sessions.loggedOut(useSession(token, true), token, events);
            return Protocol.object();
        });
        router.register(DomainRequest.AUTH_PASSWORD_CHANGE.name(), withPasswordCapacity((payload, peer) -> {
            long userId = router.authenticatedUserId(peer);
            changePassword(userId, sessions.boundSessionKey(userId, peer), payload);
            sessions.passwordChanged(userId, peer);
            return Protocol.object();
        }));
        return sessions;
    }

    private enum PasswordChangeResult { CHANGED, INVALID_SESSION, FORBIDDEN, WRONG_PASSWORD, SAME_PASSWORD }

    private void changePassword(long userId, UUID sessionKey, ObjectNode payload) throws Protocol.Failure {
        String current = text(payload, "currentPassword");
        String next = text(payload, "newPassword");
        var problem = AuthValidation.validateNewPassword(next);
        if (current.isEmpty()) throw new Protocol.Failure("VALIDATION", "Vui lòng nhập mật khẩu hiện tại.");
        if (problem.isPresent()) throw new Protocol.Failure("VALIDATION", problem.get());
        if (!passwords.supports(next)) {
            throw new Protocol.Failure("VALIDATION", "Mật khẩu vượt quá độ dài mà thuật toán hỗ trợ.");
        }

        PasswordChangeResult result = transact(db -> {
            String hash = AccountRepository.lockPasswordHash(db, userId);
            if (hash == null || !AccountRepository.isLiveSession(db, userId, sessionKey)) {
                return PasswordChangeResult.INVALID_SESSION;
            }
            if (!AccountRepository.hasUserRole(db, userId)) return PasswordChangeResult.FORBIDDEN;
            if (!passwords.verify(current, hash)) return PasswordChangeResult.WRONG_PASSWORD;
            if (current.equals(next)) return PasswordChangeResult.SAME_PASSWORD;

            AccountRepository.updatePasswordHash(db, userId, passwords.hash(next));
            AccountRepository.endSessions(db, userId);
            return PasswordChangeResult.CHANGED;
        });

        switch (result) {
            case CHANGED -> { }
            case INVALID_SESSION -> throw SessionCredential.invalid();
            case FORBIDDEN -> throw new Protocol.Failure("FORBIDDEN", "Cần quyền User để đổi mật khẩu.");
            case WRONG_PASSWORD -> throw new Protocol.Failure("INVALID_CREDENTIALS", "Mật khẩu hiện tại không đúng.");
            case SAME_PASSWORD -> throw new Protocol.Failure("VALIDATION", "Mật khẩu mới phải khác mật khẩu hiện tại.");
        }
    }

    private ObjectNode bindResult(ServerSessionManager sessions, MessageRouter.Events peer, ObjectNode result)
            throws Protocol.Failure {
        sessions.bind(peer, result.path("sessionToken").textValue());
        return result;
    }

    void requireAdmin(long id, String token) throws Protocol.Failure {
        UUID key = SessionCredential.key(token);
        if (!transact(db -> {
            try (var query = db.prepareStatement("""
                    SELECT 1 FROM user_sessions s JOIN user_roles ur USING(user_id) JOIN roles r USING(role_id)
                    WHERE s.user_id = ? AND s.session_id = ? AND s.ended_at IS NULL
                    AND s.login_role = 'ADMIN' AND r.role_code = 'ADMIN'
                    """)) {
                query.setLong(1, id);
                query.setObject(2, key);
                try (var rows = query.executeQuery()) { return rows.next(); }
            }
        })) throw new Protocol.Failure("FORBIDDEN", "Cần quyền quản trị.");
    }

    private MessageRouter.Handler withPasswordCapacity(MessageRouter.Handler handler) {
        return (payload, events) -> {
            if (!passwordWork.tryAcquire()) throw new Protocol.Failure("BUSY", "Server đang bận. Vui lòng thử lại.");
            try {
                return handler.handle(payload, events);
            } finally {
                passwordWork.release();
            }
        };
    }

    private ObjectNode register(ObjectNode payload) throws Protocol.Failure {
        String role = payload.has("role") ? text(payload, "role") : "USER";
        String username = text(payload, "username").trim();
        String name = text(payload, "fullName").trim();
        String email = text(payload, "email").trim();
        String password = text(payload, "password");
        var problem = AuthValidation.validateRegister(name, username, email, password, password);
        if (problem.isPresent()) throw new Protocol.Failure("VALIDATION", problem.get());
        if (!"USER".equals(role) || !passwords.supports(password))
            throw new Protocol.Failure("VALIDATION", "Quyền hoặc độ dài mật khẩu không hợp lệ.");

        String encoded = passwords.hash(password);
        String token = SessionCredential.issue();
        UUID key = SessionCredential.key(token);
        var result = transact(db -> {
            var account = AccountRepository.create(db, username, name, email, encoded);
            if (account == null) return null;
            return start(db, account, "USER", token, key, null);
        });
        if (result == null) throw new Protocol.Failure("DUPLICATE", "Tên đăng nhập hoặc email đã được sử dụng.");
        return result;
    }

    private ObjectNode login(ObjectNode payload, String ip) throws Protocol.Failure {
        String identifier = text(payload, "identifier").trim();
        String password = text(payload, "password");
        String role = payload.has("role") ? text(payload, "role") : "USER";
        if ((!role.equals("USER") && !role.equals("ADMIN")) || identifier.isEmpty() || password.isEmpty())
            throw new Protocol.Failure("VALIDATION", "Thông tin đăng nhập không hợp lệ.");

        String token = SessionCredential.issue();
        UUID key = SessionCredential.key(token);
        var result = transact(db -> {
            AdminUsers.releaseExpired(db, identifier);
            var account = AccountRepository.find(db, identifier, role);
            if (account == null) return null;
            boolean verified = passwords.verify(password, account.encoded());
            String status = loginStatus(account, verified);
            if ("SUCCESS".equals(status)) return start(db, account, role, token, key, ip);
            AccountRepository.recordAttempt(db, account, status, ip);
            if (verified && account.hasRole() && "LOCKED".equals(status)) return Protocol.object().put("locked", true);
            return null; // Commit the audit entry before replying with an error.
        });
        if (result != null && result.has("locked")) throw new Protocol.Failure("ACCOUNT_LOCKED", "Tài khoản đã bị khóa. Vui lòng liên hệ quản trị viên.");
        if (result == null) throw new Protocol.Failure("INVALID_CREDENTIALS", "Tài khoản hoặc mật khẩu không hợp lệ.");
        return result;
    }

    static String loginStatus(AccountRepository.Account account, boolean verified) {
        if ("LOCKED".equals(account.status())) return "LOCKED";
        if (!"ACTIVE".equals(account.status()) || !account.hasRole() || !verified) return "FAILED";
        return "SUCCESS";
    }

    private ObjectNode start(Connection db, AccountRepository.Account account, String role, String token, UUID key, String ip)
            throws SQLException {
        AccountRepository.startSession(db, account.id(), key, role);
        AccountRepository.recordAttempt(db, account, "SUCCESS", ip);
        return Protocol.object().put("userId", account.id()).put("username", account.username())
            .put("fullName", account.name()).put("email", account.email()).put("role", role).put("sessionToken", token);
    }

    /** Resolve identity for authenticated handlers from the bearer credential alone. */
    public long requireUserId(String token) throws Protocol.Failure {
        return useSession(token, false);
    }

    private long useSession(String token, boolean logout) throws Protocol.Failure {
        UUID key = SessionCredential.key(token);
        Long id = transact(db -> AccountRepository.useSession(db, key, logout));
        if (id == null) throw SessionCredential.invalid();
        return id;
    }

    private <T> T transact(DbUtil.SqlWork<T> work) throws Protocol.Failure {
        try {
            return database.inTransaction(work);
        } catch (SQLException failure) {
            LOG.error("Authentication database operation failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể truy cập dữ liệu tài khoản.");
        }
    }

    private static String text(ObjectNode payload, String field) throws Protocol.Failure {
        String value = payload.path(field).textValue();
        if (value == null || value.indexOf(0) >= 0) throw new Protocol.Failure("VALIDATION", "Trường không hợp lệ: " + field);
        return value;
    }

    void requireUserRole(long userId) throws Protocol.Failure {
        boolean hasUserRole = transact(db -> AccountRepository.hasUserRole(db, userId));
        if (!hasUserRole) {
            throw new Protocol.Failure(
                "FORBIDDEN",
                "Tài khoản không có quyền truy cập chức năng User."
        );
        }
    }


}
