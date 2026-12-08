package com.chatapp.common.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.SecretKey;

public final class GroupCrypto {
    public static final String ALGORITHM="AES-256-GCM-V1";
    private GroupCrypto() {}
    public static byte[] aad(long conversation,long sender,int version) {
        if(conversation<=0 || sender<=0 || version<=0)throw new IllegalArgumentException("Invalid message identity");
        return ByteBuffer.allocate(20).putLong(conversation).putLong(sender).putInt(version).array();
    }
    /** Each new instance requires a freshly allocated server prefix, including after restore. */
    public static final class Nonces {
        private final int prefix; private long counter;
        public Nonces(long prefix) {
            if(prefix<0 || prefix>0xffffffffL)throw new IllegalArgumentException("Invalid prefix");this.prefix=(int)prefix;
        }
        public synchronized byte[] next() {
            if(counter==Long.MAX_VALUE)throw new IllegalStateException("Allocate a new prefix");
            return ByteBuffer.allocate(12).putInt(prefix).putLong(counter++).array();
        }
    }
    public static byte[] encrypt(SecretKey key,byte[] nonce,long group,long sender,int version,String text) throws GeneralSecurityException {
        if(text==null || text.isBlank() || text.length()>4000 || text.indexOf(0)>=0)throw new IllegalArgumentException("Invalid message");
        return AesUtil.encrypt(key,nonce,aad(group,sender,version),text.getBytes(StandardCharsets.UTF_8));
    }
    public static String decrypt(SecretKey key,byte[] nonce,long group,long sender,int version,byte[] ciphertext) throws GeneralSecurityException {
        return new String(AesUtil.decrypt(key,nonce,aad(group,sender,version),ciphertext),StandardCharsets.UTF_8);
    }
}
