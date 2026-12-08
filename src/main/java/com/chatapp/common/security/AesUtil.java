package com.chatapp.common.security;

import java.security.GeneralSecurityException;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Authenticated encryption. No plaintext is returned unless the GCM tag verifies. */
public final class AesUtil {
    private AesUtil() {}
    public static SecretKey generate() throws GeneralSecurityException {
        var generator = KeyGenerator.getInstance("AES"); generator.init(256); return generator.generateKey();
    }
    public static byte[] encrypt(SecretKey key, byte[] nonce, byte[] aad, byte[] plaintext) throws GeneralSecurityException {
        return crypt(Cipher.ENCRYPT_MODE,key,nonce,aad,plaintext);
    }
    public static byte[] decrypt(SecretKey key, byte[] nonce, byte[] aad, byte[] ciphertext) throws GeneralSecurityException {
        return crypt(Cipher.DECRYPT_MODE,key,nonce,aad,ciphertext);
    }
    private static byte[] crypt(int mode, SecretKey key, byte[] nonce, byte[] aad, byte[] data) throws GeneralSecurityException {
        if (key == null || key.getEncoded().length != 32 || nonce == null || nonce.length != 12 || aad == null || data == null)
            throw new GeneralSecurityException("Invalid AES-GCM parameters");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,key,new GCMParameterSpec(128,nonce)); cipher.updateAAD(aad); return cipher.doFinal(data);
    }
}
