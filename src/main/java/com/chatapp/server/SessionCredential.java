package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

/** Only a digest of the bearer credential is stored in user_sessions.session_id. */
final class SessionCredential {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    static String issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static UUID key(String token) throws Protocol.Failure {
        if (token == null || !TOKEN.matcher(token).matches()) throw invalid();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            ByteBuffer key = ByteBuffer.wrap(digest);
            return new UUID(key.getLong(), key.getLong());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Protocol.Failure invalid() {
        return new Protocol.Failure("INVALID_SESSION", "Phiên đăng nhập đã hết hạn hoặc không hợp lệ.");
    }

    private SessionCredential() {}
}
