package com.chatapp.common.util;

import static org.junit.jupiter.api.Assertions.*;

import com.password4j.Argon2Function;
import com.password4j.Password;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.Properties;
import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** Real data from script/04_sample_data.sql, created by verify_database.py. */
class SeedDataIT {
    private Connection connect() throws Exception {
        String url = System.getenv("CHATAPP_DATA01_DB_URL");
        assertNotNull(url, "Run verify_database.py --keep-databases and set CHATAPP_DATA01_DB_URL");
        assertTrue(url.matches("jdbc:postgresql://[^/]+/data01_[0-9a-f]{10}_fresh(\\?.*)?"),
            "Only the isolated verification database is accepted");
        return DriverManager.getConnection(url,
            System.getenv("CHATAPP_TEST_DB_USERNAME"), System.getenv("CHATAPP_TEST_DB_PASSWORD"));
    }

    private Properties fixture() throws Exception {
        Properties values = new Properties();
        try (var input = getClass().getResourceAsStream("/data01/crypto-fixture.properties")) {
            assertNotNull(input);
            values.load(input);
        }
        return values;
    }

    private PrivateKey privateKey(String username) throws Exception {
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(
            Base64.getDecoder().decode(fixture().getProperty(username + ".private"))));
    }

    private byte[] unwrap(byte[] envelope, PrivateKey privateKey) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        var parameters = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT);
        cipher.init(Cipher.DECRYPT_MODE, privateKey, parameters);
        return cipher.doFinal(envelope);
    }

    private String decrypt(byte[] ciphertext, byte[] nonce, byte[] key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    @Test void demoPasswordsHaveRealArgon2idHashesAndRoles() throws Exception {
        try (var connection = connect(); var query = connection.prepareStatement("""
            SELECT u.username,u.password_hash,u.status,r.role_code FROM users u
            JOIN user_roles ur USING(user_id) JOIN roles r USING(role_id)
            WHERE u.username LIKE 'demo_%'
            """); var rows = query.executeQuery()) {
            int count = 0;
            while (rows.next()) {
                String encoded = rows.getString("password_hash");
                assertTrue(encoded.startsWith("$argon2id$"));
                var function = Argon2Function.getInstanceFromHash(encoded);
                assertTrue(Password.check("DemoChat@2026", encoded).with(function));
                assertFalse(Password.check("wrong-password", encoded).with(function));
                String user = rows.getString("username");
                assertEquals(user.equals("demo_admin") ? "ADMIN" : "USER", rows.getString("role_code"));
                assertEquals(user.equals("demo_locked") ? "LOCKED" : "ACTIVE", rows.getString("status"));
                count++;
            }
            assertEquals(5, count);
        }
    }

    @Test void storedEnvelopesDecryptBothKeyVersionsAndRejectTampering() throws Exception {
        try (var connection = connect(); var query = connection.prepareStatement("""
            SELECT u.username,u.public_key,e.encrypted_key,m.ciphertext,m.nonce,m.key_version
            FROM conversation_key_envelopes e JOIN users u USING(user_id)
            JOIN messages m ON m.conversation_id=e.conversation_id AND m.key_version=e.key_version
            ORDER BY u.username,m.key_version
            """); var rows = query.executeQuery()) {
            int count = 0;
            while (rows.next()) {
                String username = rows.getString("username");
                assertNotNull(KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(rows.getBytes("public_key"))));
                byte[] envelope = rows.getBytes("encrypted_key");
                byte[] key = unwrap(envelope, privateKey(username));
                byte[] ciphertext = rows.getBytes("ciphertext");
                byte[] nonce = rows.getBytes("nonce");
                assertEquals("[DATA-01] Secret v" + rows.getInt("key_version"), decrypt(ciphertext, nonce, key));
                // Reload the private key from persisted test data before opening again.
                assertArrayEquals(key, unwrap(envelope, privateKey(username)));
                String other = username.equals("demo_an") ? "demo_binh" : "demo_an";
                assertThrows(BadPaddingException.class, () -> unwrap(envelope, privateKey(other)));
                ciphertext[0] ^= 1;
                assertThrows(AEADBadTagException.class, () -> decrypt(ciphertext, nonce, key));
                count++;
            }
            assertEquals(5, count);
        }
    }

    @Test void departedMemberHasOnlyOldEnvelopeAndAllSessionsAreHistorical() throws Exception {
        try (var connection = connect(); var query = connection.prepareStatement("""
            SELECT e.key_version,cm.left_at FROM conversation_key_envelopes e
            JOIN users u USING(user_id)
            JOIN conversation_members cm ON cm.user_id=e.user_id AND cm.conversation_id=e.conversation_id
            WHERE u.username='demo_chi'
            """); var rows = query.executeQuery()) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt("key_version"));
            assertNotNull(rows.getObject("left_at"));
            assertFalse(rows.next(), "No new-key envelope for the departed member");
            try (var statement = connection.createStatement(); var sessions = statement.executeQuery(
                "SELECT count(*) FROM user_sessions WHERE ended_at IS NULL")) {
                assertTrue(sessions.next());
                assertEquals(0, sessions.getInt(1));
            }
        }
    }
}
