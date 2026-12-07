package com.chatapp.server;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResetRateLimiterTest {
    private final Instant start = Instant.parse("2026-01-01T00:00:00Z");

    @Test void limitsSendIntervalsEmailAndIp() {
        var limits = new ResetRateLimiter();
        assertTrue(limits.reserveSend("a", "ip", start));
        assertFalse(limits.reserveSend("a", "ip", start.plusSeconds(59)));
        assertTrue(limits.reserveSend("a", "ip", start.plusSeconds(60)));
        assertTrue(limits.reserveSend("a", "ip", start.plusSeconds(120)));
        assertFalse(limits.reserveSend("a", "ip", start.plusSeconds(180)));
        assertTrue(limits.reserveSend("a", "ip", start.plusSeconds(900)));

        var perIp = new ResetRateLimiter();
        for (int i = 0; i < 20; i++) assertTrue(perIp.reserveSend("address" + i, "ip", start));
        assertFalse(perIp.reserveSend("last", "ip", start));
        assertTrue(perIp.reserveSend("last", "ip", start.plusSeconds(900)));
    }

    @Test void resendKeepsEmailFailuresAndFailuresExpireAtBoundary() {
        var limits = new ResetRateLimiter();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        for (int i = 0; i < 5; i++) assertEquals(i == 4, limits.failedGuess("a", first, start));
        assertFalse(limits.canGuess("a", first, start));
        assertTrue(limits.canGuess("a", second, start));
        for (int i = 0; i < 5; i++) limits.failedGuess("a", second, start);
        assertFalse(limits.canGuess("a", third, start.plusSeconds(899)));
        assertTrue(limits.canGuess("a", third, start.plusSeconds(900)));
    }

    @Test void otpIsBoundToRequestAndAccountSnapshot() {
        var secrets = new ResetSecrets("test-secret-with-enough-characters");
        var account = new PasswordResetRepository.Account(1, "example@example.test", "hash");
        UUID id = UUID.randomUUID();
        var challenge = new PasswordResetRepository.Challenge(id, account, secrets.encode(id, account, "000042"), start);
        assertTrue(secrets.matches(id, challenge, "000042"));
        assertFalse(secrets.matches(UUID.randomUUID(), challenge, "000042"));
        assertFalse(secrets.matches(id, challenge, "000043"));
        assertNotEquals(secrets.encode(id, account, "000042"), secrets.encode(id,
            new PasswordResetRepository.Account(1, account.email(), "changed"), "000042"));
        assertTrue(secrets.otp().matches("[0-9]{6}"));
        assertEquals(32, secrets.password().length());
    }
}
