package com.chatapp.user.chat;

import com.chatapp.common.network.*;
import com.chatapp.common.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import javax.crypto.SecretKey;

/** Client-only E2EE; all network waits and cryptography run off the JavaFX/transport thread. */
public final class GroupCryptoClient implements AutoCloseable {
    private final BiFunction<String,ObjectNode,CompletableFuture<ObjectNode>> transport;
    private final long actor;
    private final KeyManager identity;
    private final Path trustFile;
    private final Properties trusted = new Properties();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
    private final Map<String,SecretKey> keys = new HashMap<>();
    private final Map<String,GroupCrypto.Nonces> nonces = new HashMap<>();
    private record Pending(long group,String text,ObjectNode payload) {}
    private final Map<String,Pending> pending = new LinkedHashMap<>();
    private AutoCloseable events;
    public GroupCryptoClient(HeartbeatTask wire,long actor,KeyManager identity,Path trustFile) throws Exception {
        this(wire::request,actor,identity,trustFile);
        events=wire.onEvent(event -> {
            if("GROUP_CHANGED".equals(event.path("event").asText())
                && Set.of("ADD","REMOVE","LEFT","KEY_CHANGED","PROMOTE").contains(event.at("/payload/change").asText()))
                prepare(event.at("/payload/conversationId").asLong()).exceptionally(failure -> null);
        });
    }
    public GroupCryptoClient(BiFunction<String,ObjectNode,CompletableFuture<ObjectNode>> transport,
                             long actor,KeyManager identity,Path trustFile) throws Exception {
        this.transport=transport;this.actor=actor;this.identity=identity;this.trustFile=trustFile;
        if(Files.exists(trustFile))try(var in=Files.newInputStream(trustFile)){trusted.load(in);}
    }
    private JsonNode call(String type,ObjectNode payload){return transport.apply(type,payload).join().path("result");}
    private <T> CompletableFuture<T> work(Callable<T> action) {
        return CompletableFuture.supplyAsync(() -> {try{return action.call();}catch(Exception e){throw new CompletionException(e);}},worker);
    }
    public CompletableFuture<Void> register() {
        return work(() -> {call("KEY_REGISTER",Protocol.object().put("publicKey",Base64.getEncoder().encodeToString(identity.publicKey().getEncoded())));return null;});
    }
    public CompletableFuture<Integer> prepare(long group){return work(() -> ready(group));}
    private record Roster(int version,long revision,boolean pending,List<JsonNode> members) {}
    private Roster roster(long group) {
        var members=new ArrayList<JsonNode>();long after=0,revision=-1;int version=-1;boolean pending=false;
        do {
            var page=call("KEY_STATE",Protocol.object().put("conversationId",group).put("afterUserId",after));
            if(!page.path("encrypted").asBoolean())return null;
            if(revision>=0 && (revision!=page.path("membershipRevision").asLong() || version!=page.path("keyVersion").asInt()))
                throw new IllegalStateException("Danh sách thành viên đã thay đổi. Vui lòng thử lại.");
            revision=page.path("membershipRevision").asLong();version=page.path("keyVersion").asInt();pending=page.path("rotationPending").asBoolean();
            var rows=page.path("members");
            for(var row:rows){long id=row.path("userId").asLong();if(id<=after)throw new IllegalStateException("Invalid roster");members.add(row);after=id;}
            if(rows.size()<40)break;
        }while(true);
        return new Roster(version,revision,pending,List.copyOf(members));
    }
    private int ready(long group) throws Exception {
        var roster=roster(group);
        if(roster==null)return 0;
        if(!roster.pending())return roster.version();
        if(roster.members().stream().noneMatch(m->m.path("userId").asLong()==actor && "ADMIN".equals(m.path("role").asText())))
            throw new IllegalStateException("Đang chờ quản trị viên xoay khóa nhóm.");
        var key=AesUtil.generate();String operation=UUID.randomUUID().toString();var rows=new ArrayList<ObjectNode>();
        for(var member:roster.members()) {
            var publicKey=RsaUtil.decode(Base64.getDecoder().decode(member.path("publicKey").asText()));
            String fingerprint=RsaUtil.fingerprint(publicKey),id=Long.toString(member.path("userId").asLong());
            if(!fingerprint.equals(member.path("fingerprint").asText()))throw new GeneralSecurityException("Invalid fingerprint");
            String previous=trusted.getProperty(id);
            if(previous!=null && !previous.equals(fingerprint))throw new GeneralSecurityException("Public key thành viên đã đổi: "+id);
            trusted.setProperty(id,fingerprint);
            rows.add(Protocol.object().put("userId",Long.parseLong(id)).put("fingerprint",fingerprint)
                .put("wrappedKey",Base64.getEncoder().encodeToString(RsaUtil.wrap(key,publicKey))));
        }
        var out=new java.io.ByteArrayOutputStream();trusted.store(out,"Trusted member fingerprints (TOFU)");
        KeyManager.atomicWrite(trustFile,out.toByteArray(),true);
        for(int start=0;start<rows.size();start+=40) {
            var payload=rotation(group,roster,operation);var batch=payload.putArray("envelopes");
            rows.subList(start,Math.min(start+40,rows.size())).forEach(batch::add);call("KEY_STAGE",payload);
        }
        int committed=call("GROUP_KEY_COMMIT",rotation(group,roster,operation)).path("keyVersion").asInt();
        keys.put(group+":"+committed,key);return committed;
    }
    private static ObjectNode rotation(long group,Roster roster,String operation) {
        return Protocol.object().put("conversationId",group).put("keyVersion",roster.version())
            .put("membershipRevision",roster.revision()).put("operationId",operation);
    }
    private SecretKey key(long group,int version) throws Exception {
        String id=group+":"+version;var key=keys.get(id);
        if(key==null) {
            var envelope=call("KEY_GET",Protocol.object().put("conversationId",group).put("keyVersion",version));
            if(!RsaUtil.ALGORITHM.equals(envelope.path("algorithm").asText()))throw new GeneralSecurityException("Unsupported key suite");
            key=RsaUtil.unwrap(Base64.getDecoder().decode(envelope.path("wrappedKey").asText()),identity.privateKey());keys.put(id,key);
        }
        return key;
    }
    public CompletableFuture<ObjectNode> encrypt(long group,String clientId,String text) {
        return work(() -> {
            var previous=pending.get(clientId);
            if(previous!=null) {
                if(previous.group()!=group || !previous.text().equals(text))throw new IllegalArgumentException("Message id reused");
                return previous.payload().deepCopy();
            }
            int version=ready(group);if(version<=0)throw new GeneralSecurityException("Nhóm không bật mã hóa.");
            String id=group+":"+version;var key=key(group,version);var generator=nonces.get(id);
            if(generator==null) {
                long prefix=call("KEY_ALLOCATE_PREFIX",Protocol.object().put("conversationId",group).put("keyVersion",version)).path("prefix").asLong(-1);
                generator=new GroupCrypto.Nonces(prefix);nonces.put(id,generator);
            }
            byte[] nonce=generator.next();
            var payload=Protocol.object().put("conversationId",group).put("clientMessageId",clientId)
                .put("keyVersion",version).put("algorithm",GroupCrypto.ALGORITHM).put("nonce",Base64.getEncoder().encodeToString(nonce))
                .put("ciphertext",Base64.getEncoder().encodeToString(GroupCrypto.encrypt(key,nonce,group,actor,version,text)));
            pending.put(clientId,new Pending(group,text,payload));
            if(pending.size()>256)pending.remove(pending.keySet().iterator().next());
            return payload.deepCopy();
        });
    }
    public CompletableFuture<ObjectNode> decrypt(JsonNode row) {
        return work(() -> {
            var message=(ObjectNode)(row.has("message")?row.path("message"):row).deepCopy();
            if(!GroupCrypto.ALGORITHM.equals(message.path("algorithm").asText()))throw new GeneralSecurityException("Unsupported message suite");
            long group=message.path("conversationId").asLong();int version=message.path("keyVersion").asInt();
            String text=GroupCrypto.decrypt(key(group,version),Base64.getDecoder().decode(message.path("nonce").asText()),
                group,message.path("senderId").asLong(),version,Base64.getDecoder().decode(message.path("ciphertext").asText()));
            message.remove(List.of("ciphertext","nonce","algorithm","keyVersion"));return message.put("text",text);
        });
    }
    public CompletableFuture<char[]> backup() {
        return work(() -> {
            char[] code=KeyManager.recoveryCode();
            try {
                long revision=call("KEY_BACKUP_GET",Protocol.object()).path("revision").asLong();
                call("KEY_BACKUP_PUT",Protocol.object().put("revision",revision).put("formatVersion",1)
                    .put("fingerprint",identity.fingerprint()).put("blob",Base64.getEncoder().encodeToString(identity.backup(code))));return code;
            }catch(Exception e){Arrays.fill(code,(char)0);throw e;}
        });
    }
    public String fingerprint() throws GeneralSecurityException{return identity.fingerprint();}
    @Override public void close() {
        try{if(events!=null)events.close();}catch(Exception ignored){}
        worker.shutdownNow();identity.close();
    }
}
