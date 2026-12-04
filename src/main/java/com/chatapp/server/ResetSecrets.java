package com.chatapp.server;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class ResetSecrets {
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec secret;

    ResetSecrets(String secret) {
        this.secret = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    String otp() { return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)); }

    String password() {
        byte[] entropy = new byte[24];
        random.nextBytes(entropy);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
    }

    String encode(UUID id, PasswordResetRepository.Account account, String otp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            String message = id + "\n" + account.id() + "\n" + account.email() + "\n" + account.hash() + "\n" + otp;
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HMAC unavailable", failure);
        }
    }

    boolean matches(UUID id, PasswordResetRepository.Challenge challenge, String otp) {
        return MessageDigest.isEqual(
            encode(id, challenge.account(), otp).getBytes(StandardCharsets.US_ASCII),
            challenge.encoded().getBytes(StandardCharsets.US_ASCII));
    }
}
