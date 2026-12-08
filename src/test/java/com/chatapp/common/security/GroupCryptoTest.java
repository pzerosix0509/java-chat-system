package com.chatapp.common.security;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class GroupCryptoTest {
    @TempDir Path temp;
    @Test void authenticatesTextAndEveryAadField() throws Exception {
        var key=AesUtil.generate();byte[] nonce=new GroupCrypto.Nonces(42).next();
        var cipher=GroupCrypto.encrypt(key,nonce,10,20,1,"Xin chào 🔐");
        assertEquals("Xin chào 🔐",GroupCrypto.decrypt(key,nonce,10,20,1,cipher));
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(AesUtil.generate(),nonce,10,20,1,cipher));
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(key,nonce,11,20,1,cipher));
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(key,nonce,10,21,1,cipher));
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(key,nonce,10,20,2,cipher));
        cipher[0]^=1;
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(key,nonce,10,20,1,cipher));
    }
    @Test void validatesBoundaryAndNonceTampering() throws Exception {
        var key=AesUtil.generate();byte[] nonce=new byte[12];
        assertThrows(IllegalArgumentException.class,()->GroupCrypto.encrypt(key,nonce,1,1,1," "));
        assertThrows(IllegalArgumentException.class,()->GroupCrypto.encrypt(key,nonce,1,1,1,"x".repeat(4001)));
        assertThrows(GeneralSecurityException.class,()->GroupCrypto.encrypt(key,new byte[11],1,1,1,"x"));
        assertThrows(IllegalArgumentException.class,()->GroupCrypto.aad(0,1,1));
        var cipher=GroupCrypto.encrypt(key,nonce,1,1,1,"x".repeat(4000));
        assertEquals(4000,GroupCrypto.decrypt(key,nonce,1,1,1,cipher).length());
        nonce[0]=1;assertThrows(GeneralSecurityException.class,()->GroupCrypto.decrypt(key,nonce,1,1,1,cipher));
    }
    @Test void concurrentNoncesAreUniqueAndDifferentPrefixesNeverOverlap() throws Exception {
        var generator=new GroupCrypto.Nonces(0xffffffffL);var values=ConcurrentHashMap.<String>newKeySet();
        try(var pool=Executors.newFixedThreadPool(8)) {
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<1000;i++)tasks.add(pool.submit(()->assertTrue(values.add(HexFormat.of().formatHex(generator.next())))));
            for(var task:tasks)task.get();
        }
        assertEquals(1000,values.size());
        assertFalse(values.contains(HexFormat.of().formatHex(new GroupCrypto.Nonces(0).next())));
        assertThrows(IllegalArgumentException.class,()->new GroupCrypto.Nonces(-1));
        assertThrows(IllegalArgumentException.class,()->new GroupCrypto.Nonces(0x100000000L));
    }
    @Test void rsaUsesExactSuiteAndRejectsWrongKeyOrMalformedEnvelope() throws Exception {
        var pair=RsaUtil.generate();var key=AesUtil.generate();
        var wrapped=RsaUtil.wrap(key,RsaUtil.decode(pair.getPublic().getEncoded()));
        assertEquals(384,wrapped.length);assertArrayEquals(key.getEncoded(),RsaUtil.unwrap(wrapped,pair.getPrivate()).getEncoded());
        assertEquals(64,RsaUtil.fingerprint(pair.getPublic()).length());
        assertThrows(GeneralSecurityException.class,()->RsaUtil.unwrap(wrapped,RsaUtil.generate().getPrivate()));
        assertThrows(GeneralSecurityException.class,()->RsaUtil.unwrap(new byte[383],pair.getPrivate()));
        var weak=KeyPairGenerator.getInstance("RSA");weak.initialize(2048);
        assertThrows(GeneralSecurityException.class,()->RsaUtil.decode(weak.generateKeyPair().getPublic().getEncoded()));
    }
    @Test void protectedStoreSurvivesRestartAndRecoveryWithoutReplacingOnFailure() throws Exception {
        var file=temp.resolve("identity.p12");char[] password="Local password 2026!".toCharArray();
        var original=KeyManager.create(file,password);String fingerprint=original.fingerprint();
        var key=AesUtil.generate();byte[] envelope=RsaUtil.wrap(key,original.publicKey());
        char[] code=KeyManager.recoveryCode();byte[] backup=original.backup(code);original.close();
        var reopened=KeyManager.open(file,password);
        assertArrayEquals(key.getEncoded(),RsaUtil.unwrap(envelope,reopened.privateKey()).getEncoded());reopened.close();
        byte[] before=Files.readAllBytes(file);
        assertThrows(Exception.class,()->KeyManager.create(file,password));
        assertThrows(Exception.class,()->KeyManager.open(file,"Wrong password 2026".toCharArray()));
        assertThrows(Exception.class,()->KeyManager.restore(file,backup,"Wrong recovery code".toCharArray(),password,fingerprint));
        assertThrows(Exception.class,()->KeyManager.restore(file,backup,code,password,"00".repeat(32)));
        assertArrayEquals(before,Files.readAllBytes(file));
        var restored=KeyManager.restore(temp.resolve("restored.p12"),backup,code,password,fingerprint);
        assertArrayEquals(key.getEncoded(),RsaUtil.unwrap(envelope,restored.privateKey()).getEncoded());restored.close();
        backup[backup.length-1]^=1;
        assertThrows(Exception.class,()->KeyManager.restore(file,backup,code,password,fingerprint));
        assertArrayEquals(before,Files.readAllBytes(file));
    }

    @Test void rejectsMalformedKeyMaterialAndEmptyIdentityStores() throws Exception {
        var aes=AesUtil.generate();byte[] nonce=new byte[12],aad=new byte[20],data=new byte[]{1};
        assertThrows(GeneralSecurityException.class,()->AesUtil.encrypt(null,nonce,aad,data));
        assertThrows(GeneralSecurityException.class,()->AesUtil.encrypt(new javax.crypto.spec.SecretKeySpec(new byte[16],"AES"),nonce,aad,data));
        assertThrows(GeneralSecurityException.class,()->AesUtil.encrypt(aes,null,aad,data));
        assertThrows(GeneralSecurityException.class,()->AesUtil.encrypt(aes,nonce,null,data));
        assertThrows(GeneralSecurityException.class,()->AesUtil.encrypt(aes,nonce,aad,null));
        var pair=RsaUtil.generate();
        assertThrows(GeneralSecurityException.class,()->RsaUtil.wrap(null,pair.getPublic()));
        assertThrows(GeneralSecurityException.class,()->RsaUtil.wrap(new javax.crypto.spec.SecretKeySpec(new byte[16],"AES"),pair.getPublic()));
        assertThrows(GeneralSecurityException.class,()->RsaUtil.unwrap(null,pair.getPrivate()));
        assertThrows(GeneralSecurityException.class,()->RsaUtil.fingerprint(null));
        assertThrows(IllegalArgumentException.class,()->KeyManager.read(data,null));
        assertThrows(IllegalArgumentException.class,()->KeyManager.read(data,new char[11]));
        char[] pass="Local test password!".toCharArray();
        assertThrows(GeneralSecurityException.class,()->KeyManager.read(null,pass));
        assertThrows(GeneralSecurityException.class,()->KeyManager.read(new byte[32001],pass));
        var empty=KeyStore.getInstance("PKCS12");empty.load(null,null);
        var out=new java.io.ByteArrayOutputStream();empty.store(out,pass);
        assertThrows(GeneralSecurityException.class,()->KeyManager.read(out.toByteArray(),pass));
        var source=KeyManager.create(temp.resolve("source.p12"),pass);
        var store=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(temp.resolve("source.p12"))){store.load(in,pass);}
        var certificate=store.getCertificate("chat-identity");store.deleteEntry("chat-identity");store.setCertificateEntry("chat-identity",certificate);
        out.reset();store.store(out,pass);
        assertThrows(GeneralSecurityException.class,()->KeyManager.read(out.toByteArray(),pass));source.close();
        var destination=temp.resolve("exclusive");KeyManager.atomicWrite(destination,data,false);
        assertThrows(FileAlreadyExistsException.class,()->KeyManager.atomicWrite(destination,new byte[]{2},false));
        assertArrayEquals(data,Files.readAllBytes(destination));
        KeyManager.atomicWrite(destination,new byte[]{3},true);assertArrayEquals(new byte[]{3},Files.readAllBytes(destination));
    }
}
