package com.chatapp.user.chat;

import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GroupCryptoClientTest {
    @TempDir Path temp;
    KeyManager identity;GroupCryptoClient client;ObjectNode state;
    SecretKey groupKey;String envelopeAlgorithm=RsaUtil.ALGORITHM;int stages,commits,version=1;
    boolean changingPages,invalidOrder;String fingerprint;
    @BeforeEach void setup() throws Exception {
        identity=KeyManager.create(temp.resolve("identity"),"Client test password!".toCharArray());fingerprint=identity.fingerprint();
        groupKey=AesUtil.generate();state=Protocol.object().put("encrypted",true).put("keyVersion",1).put("membershipRevision",1).put("rotationPending",false);
        state.putArray("members").add(member(1,"ADMIN"));
        client=new GroupCryptoClient((type,p)-> {
            try{return CompletableFuture.completedFuture(Protocol.object().set("result",answer(type,p)));}
            catch(Exception e){return CompletableFuture.failedFuture(e);}
        },1,identity,temp.resolve("trust"));
    }
    @AfterEach void close(){client.close();}
    ObjectNode member(long id,String role)throws Exception {
        return Protocol.object().put("userId",id).put("role",role).put("publicKey",Base64.getEncoder().encodeToString(identity.publicKey().getEncoded())).put("fingerprint",fingerprint);
    }
    JsonNode answer(String type,ObjectNode p)throws Exception {
        return switch(type) {
            case "KEY_STATE" -> {
                long after=p.path("afterUserId").asLong();var page=state.deepCopy();
                if(after>0){page.withArray("members").removeAll();page.withArray("members").add(member(invalidOrder?after:after+1,"MEMBER"));
                    if(changingPages)page.put("membershipRevision",2);}
                yield page;
            }
            case "KEY_GET" -> Protocol.object().put("algorithm",envelopeAlgorithm).put("wrappedKey",Base64.getEncoder().encodeToString(RsaUtil.wrap(groupKey,identity.publicKey())));
            case "KEY_ALLOCATE_PREFIX" -> Protocol.object().put("prefix",123);
            case "KEY_STAGE" -> {stages++;assertTrue(p.path("envelopes").size()<=40);yield Protocol.object();}
            case "GROUP_KEY_COMMIT" -> {commits++;yield Protocol.object().put("keyVersion",++version);}
            default -> Protocol.object();
        };
    }
    @Test void retriesUseIdenticalCiphertextAndRejectIdReuseOrTamper()throws Exception {
        var p=client.encrypt(7,"one","hello").join();
        assertEquals(p,client.encrypt(7,"one","hello").join());
        assertThrows(CompletionException.class,()->client.encrypt(8,"one","hello").join());
        assertThrows(CompletionException.class,()->client.encrypt(7,"one","different").join());
        p.put("senderId",1);
        assertEquals("hello",client.decrypt(p).join().path("text").asText());
        var nested=Protocol.object().set("message",p);
        assertEquals("hello",client.decrypt(nested).join().path("text").asText());
        assertNotEquals(p.path("nonce"),client.encrypt(7,"two","hello").join().path("nonce"));
        p.put("algorithm","AES-CBC");assertThrows(CompletionException.class,()->client.decrypt(p).join());
    }
    @Test void pendingMemberCannotRotateAndPlainGroupsCannotSendEncrypted() {
        state.put("rotationPending",true);((ObjectNode)state.path("members").get(0)).put("role","MEMBER");
        assertThrows(CompletionException.class,()->client.prepare(7).join());assertEquals(0,commits);
        state.put("encrypted",false);
        assertEquals(0,client.prepare(7).join());
        assertThrows(CompletionException.class,()->client.encrypt(7,"id","hello").join());
    }
    @Test void batchesRosterAndRejectsConcurrentMembershipChanges()throws Exception {
        state.put("rotationPending",true);var rows=state.withArray("members");rows.removeAll();
        for(int i=1;i<=40;i++)rows.add(member(i,i==1?"ADMIN":"MEMBER"));
        changingPages=true;
        assertThrows(CompletionException.class,()->client.prepare(7).join());assertEquals(0,stages);
        changingPages=false;invalidOrder=true;
        assertThrows(CompletionException.class,()->client.prepare(7).join());assertEquals(0,stages);
        invalidOrder=false;
        assertEquals(2,client.prepare(7).join());assertEquals(2,stages);assertEquals(1,commits);
    }
    @Test void rejectsFingerprintMismatchAndPinnedIdentityReplacement()throws Exception {
        state.put("rotationPending",true);
        ((ObjectNode)state.path("members").get(0)).put("fingerprint","00".repeat(32));
        assertThrows(CompletionException.class,()->client.prepare(7).join());assertEquals(0,commits);
        ((ObjectNode)state.path("members").get(0)).put("fingerprint",fingerprint);
        client.prepare(7).join();assertEquals(1,commits);
        var different=RsaUtil.generate();
        ((ObjectNode)state.path("members").get(0)).put("publicKey",Base64.getEncoder().encodeToString(different.getPublic().getEncoded()))
            .put("fingerprint",RsaUtil.fingerprint(different.getPublic()));
        assertThrows(CompletionException.class,()->client.prepare(7).join());assertEquals(1,commits);
    }
    @Test void rejectsLegacyEnvelopeRatherThanDowngrading() {
        envelopeAlgorithm="RSA-OAEP-SHA1";
        assertThrows(CompletionException.class,()->client.encrypt(7,"id","hello").join());
    }
}
