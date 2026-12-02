package com.chatapp.server;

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
        router.register(DomainRequest.AUTH_REGISTER.name(), withPasswordCapacity((payload, events) -> register(payload)));
        router.register(DomainRequest.AUTH_LOGIN.name(), withPasswordCapacity((payload, events) -> login(payload)));
        router.register(DomainRequest.AUTH_LOGOUT.name(), (payload, events) -> {
            useSession(text(payload, "sessionToken"), true);
            return Protocol.object();
        });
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
            return start(db, account, "USER", token, key);
        });
        if (result == null) throw new Protocol.Failure("DUPLICATE", "Tên đăng nhập hoặc email đã được sử dụng.");
        return result;
    }

    private ObjectNode login(ObjectNode payload) throws Protocol.Failure {
        String identifier = text(payload, "identifier").trim();
        String password = text(payload, "password");
        String role = payload.has("role") ? text(payload, "role") : "USER";
        if ((!role.equals("USER") && !role.equals("ADMIN")) || identifier.isEmpty() || password.isEmpty())
            throw new Protocol.Failure("VALIDATION", "Thông tin đăng nhập không hợp lệ.");

        String token = SessionCredential.issue();
        UUID key = SessionCredential.key(token);
        var result = transact(db -> {
            var account = AccountRepository.find(db, identifier, role);
            if (account == null) return null;
            String status = loginStatus(account, passwords.verify(password, account.encoded()));
            if ("SUCCESS".equals(status)) return start(db, account, role, token, key);
            AccountRepository.recordAttempt(db, account, status);
            return null; // Commit the audit entry before replying with an error.
        });
        if (result == null) throw new Protocol.Failure("INVALID_CREDENTIALS", "Tài khoản hoặc mật khẩu không hợp lệ.");
        return result;
    }

    static String loginStatus(AccountRepository.Account account, boolean verified) {
        if ("LOCKED".equals(account.status())) return "LOCKED";
        if (!"ACTIVE".equals(account.status()) || !account.hasRole() || !verified) return "FAILED";
        return "SUCCESS";
    }

    private ObjectNode start(Connection db, AccountRepository.Account account, String role, String token, UUID key)
            throws SQLException {
        AccountRepository.startSession(db, account.id(), key);
        AccountRepository.recordAttempt(db, account, "SUCCESS");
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
}
