package com.chatapp.common.security;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Client-only identity store. Passwords/recovery codes are never sent to the server. */
public final class KeyManager {
    private static final String ALIAS="chat-identity";
    private final KeyStore store;
    private final char[] password;
    private KeyManager(KeyStore store,char[] password){this.store=store;this.password=password.clone();}
    private static void password(char[] value) {
        if(value==null || value.length<12)throw new IllegalArgumentException("Mật khẩu kho khóa cần ít nhất 12 ký tự.");
    }
    public static KeyManager open(Path file,char[] password) throws Exception {
        password(password);return read(Files.readAllBytes(file),password);
    }
    public static KeyManager read(byte[] bytes,char[] password) throws Exception {
        password(password);
        if(bytes==null || bytes.length>32000)throw new GeneralSecurityException("Invalid identity backup");
        var store=KeyStore.getInstance("PKCS12");store.load(new ByteArrayInputStream(bytes),password);
        if(store.size()!=1 || !store.isKeyEntry(ALIAS))throw new GeneralSecurityException("Invalid identity store");
        var result=new KeyManager(store,password);
        var test=AesUtil.generate();
        if(!MessageDigest.isEqual(test.getEncoded(),RsaUtil.unwrap(RsaUtil.wrap(test,result.publicKey()),result.privateKey()).getEncoded()))
            throw new GeneralSecurityException("Identity mismatch");
        return result;
    }
    public static KeyManager create(Path file,char[] password) throws Exception {
        password(password);
        if(Files.exists(file))throw new FileAlreadyExistsException(file.toString());
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp=Files.createTempDirectory(file.toAbsolutePath().getParent(),"identity-");
        protect(temp);
        Path generated=temp.resolve("identity.p12");
        try {
            String exe=System.getProperty("os.name").startsWith("Windows")?"keytool.exe":"keytool";
            var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",exe).toString(),
                "-genkeypair","-alias",ALIAS,"-dname","CN=Chat identity","-keyalg","RSA","-keysize","3072",
                "-validity","36500","-storetype","PKCS12","-keystore",generated.toString(),"-storepass:env","CHAT_KEYSTORE_SECRET","-noprompt");
            builder.environment().put("CHAT_KEYSTORE_SECRET",new String(password));
            var process=builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if(!process.waitFor(60,TimeUnit.SECONDS) || process.exitValue()!=0)throw new GeneralSecurityException("Cannot create identity");
            } finally {process.destroyForcibly();}
            byte[] bytes=Files.readAllBytes(generated);var result=read(bytes,password);
            atomicWrite(file,bytes,false);return result;
        } finally {Files.deleteIfExists(generated);Files.deleteIfExists(temp);}
    }
    public PublicKey publicKey() throws GeneralSecurityException {return store.getCertificate(ALIAS).getPublicKey();}
    public PrivateKey privateKey() throws GeneralSecurityException {return (PrivateKey)store.getKey(ALIAS,password);}
    public String fingerprint() throws GeneralSecurityException {return RsaUtil.fingerprint(publicKey());}
    public byte[] backup(char[] recovery) throws Exception {
        password(recovery);var copy=KeyStore.getInstance("PKCS12");copy.load(null,null);
        copy.setKeyEntry(ALIAS,privateKey(),recovery,store.getCertificateChain(ALIAS));
        var out=new ByteArrayOutputStream();copy.store(out,recovery);return out.toByteArray();
    }
    public static KeyManager restore(Path file,byte[] backup,char[] recovery,char[] local,String expectedFingerprint) throws Exception {
        var recovered=read(backup,recovery);
        try {
            if(!recovered.fingerprint().equals(expectedFingerprint))throw new GeneralSecurityException("Fingerprint mismatch");
            byte[] bytes=recovered.backup(local);var checked=read(bytes,local);atomicWrite(file,bytes,true);return checked;
        } finally {recovered.close();}
    }
    public static char[] recoveryCode(){byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).toCharArray();}
    public void close(){Arrays.fill(password,'\0');}
    public static void atomicWrite(Path destination,byte[] bytes,boolean replace) throws IOException {
        Path parent=destination.toAbsolutePath().getParent();Files.createDirectories(parent);
        Path temp=Files.createTempFile(parent,"identity-write-",".tmp");
        try {
            protect(temp);Files.write(temp,bytes);
            if(replace)Files.move(temp,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            else Files.createLink(destination,temp);
        } finally {Files.deleteIfExists(temp);}
    }
    private static void protect(Path path) throws IOException {
        var posix=Files.getFileAttributeView(path,PosixFileAttributeView.class);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString(Files.isDirectory(path)?"rwx------":"rw-------"));
        else {
            var acl=Files.getFileAttributeView(path,AclFileAttributeView.class);
            if(acl==null)throw new IOException("Cannot protect identity storage");
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
    }
}
