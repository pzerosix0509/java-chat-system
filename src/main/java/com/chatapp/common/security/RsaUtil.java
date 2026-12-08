package com.chatapp.common.security;

import java.security.*;
import java.security.interfaces.RSAKey;
import java.security.spec.*;
import java.util.HexFormat;
import javax.crypto.*;
import javax.crypto.spec.*;

public final class RsaUtil {
    public static final String ALGORITHM = "RSA-OAEP-SHA256-MGF1-SHA256";
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA256,PSource.PSpecified.DEFAULT);
    private RsaUtil() {}
    public static KeyPair generate() throws GeneralSecurityException {
        var generator=KeyPairGenerator.getInstance("RSA"); generator.initialize(3072); return generator.generateKeyPair();
    }
    public static PublicKey decode(byte[] der) throws GeneralSecurityException {
        var key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der)); check(key); return key;
    }
    private static void check(Key key) throws GeneralSecurityException {
        if (!(key instanceof RSAKey rsa) || rsa.getModulus().bitLength()!=3072) throw new InvalidKeyException("RSA-3072 required");
    }
    public static String fingerprint(PublicKey key) throws GeneralSecurityException {
        check(key); return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }
    public static byte[] wrap(SecretKey key, PublicKey recipient) throws GeneralSecurityException {
        check(recipient);
        if(key==null || key.getEncoded().length!=32)throw new InvalidKeyException("AES-256 required");
        var cipher=Cipher.getInstance("RSA/ECB/OAEPPadding");cipher.init(Cipher.WRAP_MODE,recipient,OAEP);return cipher.wrap(key);
    }
    public static SecretKey unwrap(byte[] bytes, PrivateKey recipient) throws GeneralSecurityException {
        check(recipient); if(bytes==null || bytes.length!=384)throw new InvalidKeyException("Invalid envelope");
        var cipher=Cipher.getInstance("RSA/ECB/OAEPPadding");cipher.init(Cipher.UNWRAP_MODE,recipient,OAEP);
        var key=(SecretKey)cipher.unwrap(bytes,"AES",Cipher.SECRET_KEY);
        if(key.getEncoded().length!=32)throw new InvalidKeyException("Invalid AES key");return key;
    }
}
