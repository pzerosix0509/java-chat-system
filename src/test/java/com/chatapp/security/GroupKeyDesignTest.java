package com.chatapp.security;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SEC-01 library prototype. No production handler or database is required. */
class GroupKeyDesignTest {
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    private static final String ALIAS = "chat-identity";

    private static SecretKey newGroupKey() throws GeneralSecurityException {
        var generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        return generator.generateKey();
    }

    private static byte[] wrap(SecretKey groupKey, PublicKey recipient) throws GeneralSecurityException {
        var rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
        rsa.init(Cipher.WRAP_MODE, recipient, OAEP);
        return rsa.wrap(groupKey);
    }

    private static SecretKey unwrap(byte[] envelope, PrivateKey recipient) throws GeneralSecurityException {
        var rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
        rsa.init(Cipher.UNWRAP_MODE, recipient, OAEP);
        return (SecretKey) rsa.unwrap(envelope, "AES", Cipher.SECRET_KEY);
    }

    private static byte[] message(int mode, SecretKey key, byte[] nonce, int version, byte[] data)
            throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        // Network byte order: conversation ID, sender ID, key version.
        cipher.updateAAD(ByteBuffer.allocate(20).putLong(42).putLong(1).putInt(version).array());
        return cipher.doFinal(data);
    }

    @Test
    void returningMemberCanReadBeforeLeavingAndAfterRejoiningButNotTheGap() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        var hieu = generator.generateKeyPair();
        var van = generator.generateKeyPair();
        byte[] text = "Chào nhóm 👋".getBytes(StandardCharsets.UTF_8);
        byte[] nonce = ByteBuffer.allocate(12).putInt(1).putLong(0).array();
        var v1 = newGroupKey();
        var oldVanKey = unwrap(wrap(v1, van.getPublic()), van.getPrivate());
        assertArrayEquals(text, message(Cipher.DECRYPT_MODE, oldVanKey, nonce, 1,
                message(Cipher.ENCRYPT_MODE, v1, nonce, 1, text)));

        var v2 = newGroupKey();
        byte[] offlineEnvelope = wrap(v2, hieu.getPublic());
        byte[] ciphertext = message(Cipher.ENCRYPT_MODE, v2, nonce, 2, text);
        var hieuKey = unwrap(offlineEnvelope, hieu.getPrivate());
        assertArrayEquals(text, message(Cipher.DECRYPT_MODE, hieuKey, nonce, 2, ciphertext));
        assertThrows(InvalidKeyException.class, () -> unwrap(offlineEnvelope, van.getPrivate()));
        assertThrows(AEADBadTagException.class, () -> message(Cipher.DECRYPT_MODE, oldVanKey, nonce, 2, ciphertext));

        var v3 = newGroupKey();
        var rejoinedKey = unwrap(wrap(v3, van.getPublic()), van.getPrivate());
        assertArrayEquals(text, message(Cipher.DECRYPT_MODE, rejoinedKey, nonce, 3,
                message(Cipher.ENCRYPT_MODE, v3, nonce, 3, text)));
        assertThrows(AEADBadTagException.class, () -> message(Cipher.DECRYPT_MODE, rejoinedKey, nonce, 2, ciphertext));
        assertThrows(AEADBadTagException.class, () -> message(Cipher.DECRYPT_MODE, hieuKey, nonce, 3, ciphertext));
        ciphertext[0] ^= 1;
        assertThrows(AEADBadTagException.class, () -> message(Cipher.DECRYPT_MODE, hieuKey, nonce, 2, ciphertext));
    }

    private static char[] newCode() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret).toCharArray();
    }

    private static KeyStore readStore(byte[] bytes, char[] password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(new ByteArrayInputStream(bytes), password);
        return store;
    }

    private static byte[] export(KeyStore source, char[] current, char[] next) throws Exception {
        var target = KeyStore.getInstance("PKCS12");
        target.load(null, null);
        target.setKeyEntry(ALIAS, source.getKey(ALIAS, current), next, source.getCertificateChain(ALIAS));
        var out = new ByteArrayOutputStream();
        target.store(out, next);
        return out.toByteArray();
    }

    @Test
    void protectedBackupRestoresTheOriginalIdentityOnAnotherMachine(@TempDir Path directory) throws Exception {
        Path localFile = directory.resolve("device-a.p12");
        char[] localPassword = newCode();
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", ALIAS, "-dname", "CN=SEC-01 prototype", "-keyalg", "RSA",
                "-keysize", "3072", "-storetype", "PKCS12", "-keystore", localFile.toString(),
                "-storepass:env", "SEC01_TEMP_PASSWORD", "-noprompt");
        builder.environment().put("SEC01_TEMP_PASSWORD", new String(localPassword));
        var process = builder.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "keytool timed out");
            assertEquals(0, process.exitValue(), "keytool could not create the test identity");
        } finally {
            process.destroyForcibly();
        }
        var original = readStore(Files.readAllBytes(localFile), localPassword);
        var registered = original.getCertificate(ALIAS).getPublicKey();
        var groupKey = newGroupKey();
        byte[] envelope = wrap(groupKey, registered);
        char[] recovery = newCode();
        byte[] encryptedBackup = export(original, localPassword, recovery);
        assertThrows(IOException.class, () -> readStore(encryptedBackup, newCode()));
        var recovered = readStore(encryptedBackup, recovery);
        assertArrayEquals(registered.getEncoded(), recovered.getCertificate(ALIAS).getPublicKey().getEncoded());
        char[] newLocalPassword = newCode();
        Path restoredFile = directory.resolve("device-b.p12");
        Files.write(restoredFile, export(recovered, recovery, newLocalPassword));
        var reopened = readStore(Files.readAllBytes(restoredFile), newLocalPassword);
        var privateKey = (PrivateKey) reopened.getKey(ALIAS, newLocalPassword);
        assertArrayEquals(groupKey.getEncoded(), unwrap(envelope, privateKey).getEncoded());
        for (char[] secret : new char[][] {localPassword, recovery, newLocalPassword}) Arrays.fill(secret, '\0');
    }
}
