package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.server.mail.AuthMailTemplates;
import com.chatapp.server.mail.MailGateway;
import com.chatapp.user.auth.AuthValidation;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class PasswordResetHandler implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordResetHandler.class);
    private final DbUtil database;
    private final PasswordHasher passwords;
    private final MailGateway mail;
    private final Clock clock;
    private final ResetSecrets secrets;
    private final ResetRateLimiter limits = new ResetRateLimiter();
    private final Object[] locks = new Object[64];
    private final Semaphore confirmations = new Semaphore(2);
    private final ThreadPoolExecutor issuance = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("otp-mail-", 0).factory());

    PasswordResetHandler(DbUtil database, PasswordHasher passwords, MailGateway mail, Clock clock, String secret) {
        this.database = database;
        this.passwords = passwords;
        this.mail = mail;
        this.clock = clock;
        this.secrets = secret == null ? null : new ResetSecrets(secret);
        Arrays.setAll(locks, ignored -> new Object());
    }

    void registerHandlers(MessageRouter router) {
        router.registerPublic(DomainRequest.AUTH_RESET_REQUEST.name(), (payload, peer) -> request(payload, peer.remoteIp()));
        router.registerPublic(DomainRequest.AUTH_RESET_CONFIRM.name(), (payload, peer) -> confirm(payload));
    }

    private ObjectNode request(ObjectNode payload, String ip) throws Protocol.Failure {
        String input = payload.path("email").textValue();
        String email = AuthValidation.trim(input);
        if (!AuthValidation.validEmail(email)) throw new Protocol.Failure("VALIDATION", "Email không hợp lệ.");
        if (secrets == null) throw new Protocol.Failure("RESET_UNAVAILABLE", "Khôi phục qua email đang tạm ngừng.");

        UUID id = UUID.randomUUID();
        boolean queued = limits.reserveSend(email, ip, clock.instant());
        if (queued) {
            try {
                issuance.execute(() -> issue(email, id));
            } catch (RejectedExecutionException busy) {
                queued = false;
                LOG.warn("OTP issuance queue unavailable");
            }
        }
        // Account eligibility and SMTP outcomes do not affect the public response.
        return Protocol.object().put("requestId", id.toString()).put("retryAfterSeconds", 60).put("queued", queued);
    }

    private void issue(String email, UUID id) {
        synchronized (accountLock(email)) {
            try {
                var account = database.inTransaction(db -> PasswordResetRepository.findAccount(db, email, false));
                if (account == null) return;
                String otp = secrets.otp();
                if (AuthMailTemplates.sendOtp(mail, email, otp) != MailGateway.Result.ACCEPTED) return;
                database.inTransaction(db -> {
                    var current = PasswordResetRepository.findAccount(db, email, true);
                    if (account.equals(current)) {
                        PasswordResetRepository.replace(db, account, id, secrets.encode(id, account, otp), clock.instant());
                    }
                    return null;
                });
            } catch (SQLException failure) {
                LOG.warn("OTP issuance database operation failed (SQLSTATE {})", failure.getSQLState());
            }
        }
    }

    private ObjectNode confirm(ObjectNode payload) throws Protocol.Failure {
        if (secrets == null) throw new Protocol.Failure("RESET_UNAVAILABLE", "Khôi phục qua email đang tạm ngừng.");
        String otp = payload.path("otp").textValue();
        if (otp == null || !otp.matches("[0-9]{6}")) throw invalid();
        List<UUID> ids = readRequestIds(payload);
        String suppliedEmail = payload.path("email").textValue();
        if (payload.has("email") && !AuthValidation.validEmail(suppliedEmail)) throw invalid();
        if (ids.size() > 1 && suppliedEmail == null) throw invalid();

        if (!confirmations.tryAcquire()) throw new Protocol.Failure("BUSY", "Máy chủ đang xử lý. Vui lòng thử lại.");
        try {
            String email = suppliedEmail != null ? suppliedEmail
                : database.inTransaction(db -> PasswordResetRepository.findEmail(db, ids.getFirst()));
            if (email == null) throw invalid();

            synchronized (accountLock(email)) {
                var account = claim(email, ids, otp);
                if (account == null) throw invalid();
                String password = secrets.password();
                String encoded = passwords.hash(password);
                if (AuthMailTemplates.sendPassword(mail, email, password) != MailGateway.Result.ACCEPTED) throw retry();

                boolean changed = database.inTransaction(db -> {
                    var current = PasswordResetRepository.findAccount(db, email, true);
                    if (!account.equals(current)) return false;
                    AccountRepository.updatePasswordHash(db, account.id(), encoded);
                    AccountRepository.invalidatePendingResetTokens(db, account.id());
                    AccountRepository.endSessions(db, account.id());
                    return true;
                });
                if (!changed) throw retry();
            }
            return Protocol.object();
        } catch (SQLException failure) {
            LOG.warn("Password reset database operation failed (SQLSTATE {})", failure.getSQLState());
            throw retry();
        } finally {
            confirmations.release();
        }
    }

    private static List<UUID> readRequestIds(ObjectNode payload) throws Protocol.Failure {
        List<UUID> ids = new ArrayList<>();
        ids.add(parseRequestId(payload.path("requestId").textValue()));
        var previous = payload.get("previousRequestIds");
        if (previous != null) {
            if (!previous.isArray() || previous.size() >= DomainRequest.ResetConfirm.MAX_REQUEST_IDS) throw invalid();
            for (var id : previous) ids.add(parseRequestId(id.textValue()));
        }
        return ids;
    }

    private static UUID parseRequestId(String input) throws Protocol.Failure {
        if (input == null || input.length() != 36) throw invalid();
        try {
            return UUID.fromString(input);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    private PasswordResetRepository.Account claim(String email, List<UUID> ids, String otp) throws SQLException {
        return database.inTransaction(db -> {
            var account = PasswordResetRepository.findAccount(db, email, true);
            if (account == null) return null;
            var challenge = PasswordResetRepository.findChallenge(db, account, ids);
            var now = clock.instant();
            if (challenge == null || !now.isBefore(challenge.expiresAt())) return null;
            UUID id = challenge.requestId();
            if (!limits.canGuess(email, id, now)) return null;
            if (!secrets.matches(id, challenge, otp)) {
                if (limits.failedGuess(email, id, now)) PasswordResetRepository.consume(db, id);
                return null;
            }
            PasswordResetRepository.consume(db, id);
            return account;
        });
    }

    private Object accountLock(String email) {
        return locks[Math.floorMod(email.hashCode(), locks.length)];
    }

    private static Protocol.Failure invalid() {
        return new Protocol.Failure("OTP_INVALID_OR_EXPIRED", "Mã sai, đã hết hạn hoặc không còn hiệu lực.");
    }

    private static Protocol.Failure retry() {
        return new Protocol.Failure("RESET_RETRY_REQUIRED", "Chưa xác nhận được đặt lại mật khẩu. Hãy yêu cầu mã mới.");
    }

    @Override public void close() {
        issuance.shutdownNow();
    }
}
