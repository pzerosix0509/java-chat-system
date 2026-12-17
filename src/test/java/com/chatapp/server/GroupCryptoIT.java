package com.chatapp.server;

import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Integration tests for group management (#22) and group chat (#24). */
class GroupCryptoIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final String schema = "chat_" + UUID.randomUUID().toString().replace("-", "");
    private final List<ChatClient> clients = new ArrayList<>();
    private Connection fixture;
    private DbUtil db;
    private ChatService chat;
    private ChatServer server;
    private CompletableFuture<Void> serving;
    private int port;
    private record User(long id, String token, ChatClient wire) { }

    @BeforeEach void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        String username = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String password = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        fixture = DriverManager.getConnection(url, username, password);
        execute("CREATE SCHEMA " + schema);
        fixture.setSchema(schema);
        for (String file : new String[]{"00_database.sql","10_users_auth.sql","20_social.sql","30_conversations.sql","40_messages.sql"})
            execute(Files.readString(Path.of("database/sql/schema", file)));
        db = new DbUtil(new DatabaseConfig(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                username, password, "org.postgresql.Driver", 8));
        chat = new ChatService(db);
        startServer();
    }

    private void startServer() throws Exception {
        var router = new MessageRouter();
        var auth = new AccountAuthService(db, new PasswordHasher("argon2id"));
        var sessions = auth.registerHandlers(router, Duration.ofMinutes(5), Clock.systemUTC());
        var groups = new GroupService(db);
        new GroupHandler(auth, groups, sessions).registerHandlers(router);
        new GroupKeyHandler(new GroupKeyService(db),sessions).registerHandlers(router);
        new DirectMessageHandler(chat, sessions).registerHandlers(router);
        new GroupMessageHandler(chat, sessions).registerHandlers(router);
        var listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        server = new ChatServer(listener, router);
        serving = CompletableFuture.runAsync(() -> {
            try { server.serve(); } catch (Exception e) { throw new CompletionException(e); }
        });
    }

    @AfterEach void stop() throws Exception {
        cryptoClients.forEach(com.chatapp.user.chat.GroupCryptoClient::close);
        clients.forEach(ChatClient::close);
        if (server != null) server.close();
        if (serving != null) serving.get(10, TimeUnit.SECONDS);
        if (db != null) db.close();
        if (fixture != null) {
            if (!fixture.getAutoCommit()) { fixture.rollback(); fixture.setAutoCommit(true); }
            execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            fixture.close();
        }
    }

    private ChatClient wire() throws Exception {
        var wire = new ChatClient("127.0.0.1", port, TIMEOUT);
        clients.add(wire);
        return wire;
    }

    private User register(String name) throws Exception {
        var wire = wire();
        var result = request(wire, "AUTH_REGISTER", Protocol.object().put("username", name).put("fullName", name)
                .put("email", name + "@example.test").put("password", "ChatTest@2026"));
        return new User(result.path("userId").asLong(), result.path("sessionToken").asText(), wire);
    }

    private JsonNode request(ChatClient wire, String type, ObjectNode payload) {
        return wire.request(type, payload, TIMEOUT).join().path("result");
    }

    private String failure(Runnable request) {
        var error = assertThrows(CompletionException.class, request::run);
        return assertInstanceOf(Protocol.Failure.class, error.getCause()).code();
    }

    private void execute(String sql) throws Exception { try (var q = fixture.createStatement()) { q.execute(sql); } }
    private long count(String sql) throws Exception {
        try (var q = fixture.createStatement(); var rows = q.executeQuery(sql)) { assertTrue(rows.next()); return rows.getLong(1); }
    }

    private long createGroup(User creator, String name, String... usernames) {
        var payload = Protocol.object().put("groupName", name);
        var members = payload.putArray("memberUsernames");
        for (String username : usernames) members.add(username);
        return request(creator.wire(), "GROUP_CREATE", payload).path("conversationId").asLong();
    }

    private ObjectNode sendPayload(long conversation, String key, String text) {
        return Protocol.object().put("conversationId", conversation).put("clientMessageId", key).put("text", text);
    }

    private JsonNode send(User user, long conversation, String key, String text) {
        return request(user.wire(), "CHAT_SEND", sendPayload(conversation, key, text));
    }


    @org.junit.jupiter.api.io.TempDir Path temp;
    private final List<com.chatapp.user.chat.GroupCryptoClient> cryptoClients=new ArrayList<>();
    private final Map<Long,Path> identities=new HashMap<>();
    private com.chatapp.user.chat.GroupCryptoClient crypto(User user) throws Exception {
        Path identity=identities.computeIfAbsent(user.id(),id->temp.resolve(id+".p12"));
        char[] password="Local test password 2026!".toCharArray();
        var manager=Files.exists(identity)?com.chatapp.common.security.KeyManager.open(identity,password)
            :com.chatapp.common.security.KeyManager.create(identity,password);
        var crypto=new com.chatapp.user.chat.GroupCryptoClient((type,payload)->user.wire().request(type,payload,TIMEOUT),
            user.id(),manager,temp.resolve(user.id()+".trust"));
        cryptoClients.add(crypto);crypto.register().join();return crypto;
    }
    private long encrypted(User owner,String... names) {
        var p=Protocol.object().put("groupName","Encrypted").put("encrypted",true);var a=p.putArray("memberUsernames");
        for(var name:names)a.add(name);
        return request(owner.wire(),"GROUP_CREATE",p).path("conversationId").asLong();
    }
    private JsonNode history(User user,long group) {
        return request(user.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",group).put("limit",100)).path("messages");
    }
    private ObjectNode member(long group,User user){return Protocol.object().put("conversationId",group).put("userId",user.id());}
    private void sends(User sender,com.chatapp.user.chat.GroupCryptoClient crypto,long group,String text) {
        request(sender.wire(),"CHAT_SEND",crypto.encrypt(group,UUID.randomUUID().toString(),text).join());
    }
    @Test void realCryptoRotationOfflineRejoinRestartAndPromotion() throws Exception {
        var alice=register("alice");var bob=register("bob");var cara=register("cara");
        var a=crypto(alice);var b=crypto(bob);var c=crypto(cara);
        long group=encrypted(alice,"bob");
        assertEquals(1,a.prepare(group).join());
        sends(alice,a,group,"version one");
        var first=history(bob,group).get(0);
        assertFalse(first.has("text"));assertTrue(first.hasNonNull("ciphertext"));
        assertEquals("version one",b.decrypt(first).join().path("text").asText());
        assertEquals(0,count("SELECT count(*) FROM messages WHERE body_text IS NOT NULL"));
        assertEquals("ENCRYPTION_REQUIRED",failure(()->request(alice.wire(),"CHAT_SEND",sendPayload(group,"plain","leak"))));
        var old=a.encrypt(group,"stale","stale").join();
        request(alice.wire(),"GROUP_REMOVE_MEMBER",member(group,bob));
        assertEquals("ROTATION_PENDING",failure(()->request(alice.wire(),"CHAT_SEND",old)));
        assertEquals("FORBIDDEN",failure(()->request(bob.wire(),"KEY_GET",Protocol.object().put("conversationId",group).put("keyVersion",1))));
        assertEquals(2,a.prepare(group).join());
        assertEquals("STALE_VERSION",failure(()->request(alice.wire(),"CHAT_SEND",old)));
        sends(alice,a,group,"excluded version two");
        assertEquals("FORBIDDEN",failure(()->history(bob,group)));
        assertEquals("version one",b.decrypt(first).join().path("text").asText()); // already received remains readable
        request(alice.wire(),"GROUP_ADD_MEMBER",member(group,cara));
        assertEquals(3,a.prepare(group).join());
        sends(alice,a,group,"cara joins");
        assertEquals(1,history(cara,group).size());
        assertEquals("cara joins",c.decrypt(history(cara,group).get(0)).join().path("text").asText());
        request(alice.wire(),"GROUP_PROMOTE_MEMBER",member(group,cara));
        assertEquals(3,c.prepare(group).join()); // promotion never destroys or rotates keys
        request(alice.wire(),"GROUP_ADD_MEMBER",member(group,bob));
        assertEquals(4,c.prepare(group).join());
        sends(cara,c,group,"bob rejoins");
        assertEquals("FORBIDDEN",failure(()->request(bob.wire(),"KEY_GET",Protocol.object().put("conversationId",group).put("keyVersion",2))));
        assertEquals("FORBIDDEN",failure(()->request(bob.wire(),"KEY_GET",Protocol.object().put("conversationId",group).put("keyVersion",3))));
        String preRestartNonce=b.encrypt(group,"not-sent","pending before restart").join().path("nonce").asText();
        b.close();bob.wire().close();
        sends(alice,a,group,"offline message");
        var login=wire();
        request(login,"AUTH_RESUME",Protocol.object().put("sessionToken",bob.token()));
        var returned=new User(bob.id(),bob.token(),login);var restarted=crypto(returned);
        var permitted=history(returned,group);assertEquals(3,permitted.size());
        var texts=new ArrayList<String>();for(var row:permitted)texts.add(restarted.decrypt(row).join().path("text").asText());
        assertTrue(texts.containsAll(List.of("version one","bob rejoins","offline message")));
        var next=restarted.encrypt(group,"restart-nonce","after restart").join();
        assertFalse(Arrays.equals(Arrays.copyOf(Base64.getDecoder().decode(preRestartNonce),4),Arrays.copyOf(Base64.getDecoder().decode(next.path("nonce").asText()),4)));
        request(login,"CHAT_SEND",next);
        // Verify idempotency with the exact ciphertext packet.
        var ack=request(login,"CHAT_SEND",next);
        assertTrue(ack.path("messageId").asLong()>0);
        var duplicate=next.deepCopy().put("clientMessageId","nonce-reuse");
        assertEquals("NONCE_REUSED",failure(()->request(login,"CHAT_SEND",duplicate)));
        var tampered=((ObjectNode)permitted.get(0)).deepCopy();
        byte[] cipher=Base64.getDecoder().decode(tampered.path("ciphertext").asText());cipher[0]^=1;
        tampered.put("ciphertext",Base64.getEncoder().encodeToString(cipher));
        assertThrows(CompletionException.class,()->restarted.decrypt(tampered).join());
    }
    @Test void incompleteStagingStaleRosterAndConcurrentAdminsAreAtomic() throws Exception {
        var alice=register("alice");var bob=register("bob");var cara=register("cara");
        var a=crypto(alice);crypto(bob);crypto(cara);
        long group=encrypted(alice,"bob");a.prepare(group).join();
        request(alice.wire(),"GROUP_PROMOTE_MEMBER",member(group,bob));
        var state=request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",group));
        var base=Protocol.object().put("conversationId",group).put("keyVersion",1)
            .put("membershipRevision",state.path("membershipRevision").asLong()).put("operationId",UUID.randomUUID().toString());
        var key=com.chatapp.common.security.AesUtil.generate();
        var staged=base.deepCopy();var envelopes=staged.putArray("envelopes");
        for(var row:state.path("members")) {
            var publicKey=com.chatapp.common.security.RsaUtil.decode(Base64.getDecoder().decode(row.path("publicKey").asText()));
            envelopes.add(Protocol.object().put("userId",row.path("userId").asLong()).put("fingerprint",row.path("fingerprint").asText())
                .put("wrappedKey",Base64.getEncoder().encodeToString(com.chatapp.common.security.RsaUtil.wrap(key,publicKey))));
        }
        var partial=staged.deepCopy();partial.withArray("envelopes").remove(1);
        request(alice.wire(),"KEY_STAGE",partial);
        assertEquals("INVALID_RECIPIENTS",failure(()->request(alice.wire(),"GROUP_KEY_COMMIT",base)));
        assertEquals(1,request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",group)).path("keyVersion").asInt());
        request(alice.wire(),"KEY_STAGE",staged);
        execute("CREATE FUNCTION fail_envelope_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test commit failure' USING ERRCODE='23514'; END $$");
        execute("CREATE CONSTRAINT TRIGGER fail_envelope_commit AFTER INSERT ON conversation_key_envelopes DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_envelope_commit()");
        assertEquals("DATABASE", failure(() -> request(alice.wire(), "GROUP_KEY_COMMIT", base)));
        assertEquals(0, count("SELECT count(*) FROM conversation_key_envelopes WHERE key_version=2"));
        assertEquals(1, request(alice.wire(), "KEY_STATE", Protocol.object().put("conversationId", group)).path("keyVersion").asInt());
        assertEquals(2, count("SELECT count(*) FROM group_key_staging"));
        execute("DROP TRIGGER fail_envelope_commit ON conversation_key_envelopes");
        var other=staged.deepCopy().put("operationId",UUID.randomUUID().toString());
        request(bob.wire(),"KEY_STAGE",other);
        var commitB=other.deepCopy();commitB.remove("envelopes");
        var one=alice.wire().request("GROUP_KEY_COMMIT",base,TIMEOUT);
        var two=bob.wire().request("GROUP_KEY_COMMIT",commitB,TIMEOUT);
        CompletableFuture.allOf(one.handle((r,e)->null),two.handle((r,e)->null)).join();
        assertNotEquals(one.isCompletedExceptionally(),two.isCompletedExceptionally());
        assertEquals(2,request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",group)).path("keyVersion").asInt());
        var stale=staged.deepCopy().put("keyVersion",2).put("operationId",UUID.randomUUID().toString());
        request(alice.wire(),"KEY_STAGE",stale);
        request(alice.wire(),"GROUP_ADD_MEMBER",member(group,cara));
        stale.remove("envelopes");
        assertEquals("STALE_VERSION",failure(()->request(alice.wire(),"GROUP_KEY_COMMIT",stale)));
        assertTrue(request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",group)).path("rotationPending").asBoolean());
        assertEquals(3,a.prepare(group).join());
    }
    @Test void identityBackupIsOpaqueCasAndCannotReplaceRegisteredIdentity() throws Exception {
        var alice=register("alice");var a=crypto(alice);var bob=register("bob");crypto(bob);
        char[] code=a.backup().join();
        var backup=request(alice.wire(),"KEY_BACKUP_GET",Protocol.object());
        assertEquals(1,backup.path("revision").asInt());
        var own=request(alice.wire(),"KEY_GET_PUBLIC",Protocol.object());
        var restored=com.chatapp.common.security.KeyManager.restore(temp.resolve("restored.p12"),
            Base64.getDecoder().decode(backup.path("blob").asText()),code,"Another local password!".toCharArray(),own.path("fingerprint").asText());
        assertEquals(own.path("fingerprint").asText(),restored.fingerprint());restored.close();
        assertEquals(0,request(bob.wire(),"KEY_BACKUP_GET",Protocol.object()).path("revision").asInt());
        var stale=(ObjectNode)backup.deepCopy();stale.put("revision",0);
        assertEquals("STALE_REVISION",failure(()->request(alice.wire(),"KEY_BACKUP_PUT",stale)));
        var different=com.chatapp.common.security.RsaUtil.generate();
        assertEquals("IDENTITY_CHANGED",failure(()->request(alice.wire(),"KEY_REGISTER",Protocol.object()
            .put("publicKey",Base64.getEncoder().encodeToString(different.getPublic().getEncoded())))));
        assertEquals("VALIDATION",failure(()->request(alice.wire(),"KEY_REGISTER",Protocol.object().put("publicKey","garbage"))));
    }

    @Test void keyPermissionsMissingIdentityAndNonceOwnershipFailClosed() throws Exception {
        var alice=register("alice");var bob=register("bob");var outsider=register("outsider");
        assertFalse(request(bob.wire(),"KEY_GET_PUBLIC",Protocol.object()).hasNonNull("publicKey"));
        var a=crypto(alice);
        assertEquals("KEY_REQUIRED",failure(()->encrypted(alice,"bob")));
        assertEquals(0,count("SELECT count(*) FROM chat_groups"));
        var b=crypto(bob);long group=encrypted(alice,"bob");
        var p=Protocol.object().put("conversationId",group);
        assertEquals("FORBIDDEN",failure(()->request(outsider.wire(),"KEY_STATE",p)));
        assertEquals("FORBIDDEN",failure(()->request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",999999))));
        assertEquals("KEY_REQUIRED",failure(()->request(alice.wire(),"GROUP_ADD_MEMBER",member(group,outsider))));
        assertEquals(0,count("SELECT count(*) FROM conversation_members WHERE user_id="+outsider.id()));
        var base=Protocol.object().put("conversationId",group).put("keyVersion",0).put("membershipRevision",0).put("operationId",UUID.randomUUID().toString());
        assertEquals("FORBIDDEN",failure(()->request(bob.wire(),"GROUP_KEY_COMMIT",base)));
        assertEquals("ROTATION_PENDING",failure(()->request(alice.wire(),"KEY_ALLOCATE_PREFIX",p.deepCopy().put("keyVersion",0))));
        a.prepare(group).join();
        var ownEnvelope = request(bob.wire(), "KEY_GET", p.deepCopy().put("keyVersion", 1));
        assertEquals(ownEnvelope, request(bob.wire(), "KEY_GET", p.deepCopy().put("keyVersion", 1).put("userId", alice.id())));
        assertNotEquals(ownEnvelope.path("wrappedKey"), request(alice.wire(), "KEY_GET", p.deepCopy().put("keyVersion", 1)).path("wrappedKey"));
        var packet=a.encrypt(group,"valid","hello").join();
        var foreign=b.encrypt(group,"foreign","hello").join();
        packet.put("nonce",foreign.path("nonce").asText());
        assertEquals("INVALID_NONCE",failure(()->request(alice.wire(),"CHAT_SEND",packet)));
        assertEquals("STALE_VERSION",failure(()->request(alice.wire(),"KEY_ALLOCATE_PREFIX",p.deepCopy().put("keyVersion",99))));
        var bad=base.deepCopy().put("keyVersion",1);bad.putArray("envelopes").add(Protocol.object().put("userId",alice.id())
            .put("fingerprint","00".repeat(32)).put("wrappedKey",Base64.getEncoder().encodeToString(new byte[384])));
        assertEquals("IDENTITY_CHANGED",failure(()->request(alice.wire(),"KEY_STAGE",bad)));
        var plain=createGroup(alice,"Plain","bob");
        assertEquals("NOT_ENCRYPTED",failure(()->request(alice.wire(),"GROUP_KEY_COMMIT",base.deepCopy().put("conversationId",plain))));
        assertEquals("STALE_VERSION",failure(()->request(alice.wire(),"KEY_ALLOCATE_PREFIX",Protocol.object().put("conversationId",plain).put("keyVersion",0))));
        var malformed=Protocol.object().put("conversationId",group).put("keyVersion",Long.MAX_VALUE);
        assertEquals("VALIDATION",failure(()->request(alice.wire(),"KEY_GET",malformed)));
        assertEquals("VALIDATION",failure(()->request(alice.wire(),"KEY_BACKUP_PUT",Protocol.object().put("formatVersion",2))));
        assertEquals("IDENTITY_CHANGED",failure(()->request(alice.wire(),"KEY_BACKUP_PUT",Protocol.object().put("formatVersion",1).put("revision",0).put("fingerprint","00".repeat(32)).put("blob","AQ=="))));
        execute("UPDATE users SET status='LOCKED' WHERE user_id="+bob.id());
        assertEquals(1,a.prepare(group).join()); // B is revoked; other members still resolve the roster
    }

    @Test void actualMembershipEventsAutomaticallyRotateAndEncryptedGatewayRendersSafely() throws Exception {
        var alice=register("alice");var bob=register("bob");var cara=register("cara");
        var first=crypto(alice);var b=crypto(bob);crypto(cara);first.close();
        var heartbeat=new com.chatapp.common.network.HeartbeatTask(alice.wire(),"127.0.0.1",port,alice.token(),TIMEOUT,30);
        var identity=com.chatapp.common.security.KeyManager.open(identities.get(alice.id()),"Local test password 2026!".toCharArray());
        var automatic=new com.chatapp.user.chat.GroupCryptoClient(heartbeat,alice.id(),identity,temp.resolve("automatic.trust"));
        cryptoClients.add(automatic);
        var uiSession=com.chatapp.user.session.UserSession.instance();uiSession.attach(heartbeat);
        var gateway=new com.chatapp.user.chat.ChatClientChatGateway(true,automatic);
        try {
            long group=encrypted(alice,"bob");automatic.prepare(group).join();
            request(alice.wire(),"GROUP_ADD_MEMBER",member(group,cara));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            JsonNode state;
            do {state=request(alice.wire(),"KEY_STATE",Protocol.object().put("conversationId",group));
                if(!state.path("rotationPending").asBoolean())break;Thread.sleep(20);
            }while(System.nanoTime()<deadline);
            assertFalse(state.path("rotationPending").asBoolean());assertEquals(2,state.path("keyVersion").asInt());
            var ack=gateway.send("gateway",group,"from encrypted gateway").join();
            assertTrue(ack.messageId()>0);
            assertEquals("from encrypted gateway",gateway.history(group,null,30).join().get(0).text());
            assertEquals("from encrypted gateway",gateway.sync(group,null,30).join().get(0).text());
            var received=new CompletableFuture<String>();
            try(var listener=gateway.onMessage(message -> received.complete(message.text()))) {
                sends(bob,b,group,"encrypted live event");
                assertEquals("encrypted live event",received.get(10,TimeUnit.SECONDS));
            }
            assertTrue(gateway.searchGlobally("GATEWAY", null, 1, null).join().matches().isEmpty());
            var skipped = gateway.searchGlobally("GATEWAY", null, 1, automatic).join();
            assertTrue(skipped.matches().isEmpty());
            assertNotNull(skipped.cursor());
            var matched = gateway.searchGlobally("GATEWAY", skipped.cursor(), 1, automatic).join();
            assertEquals(ack.messageId(), matched.matches().getFirst().messageId());
            assertEquals(group, matched.matches().getFirst().conversationId());
            execute("UPDATE messages SET ciphertext=set_byte(ciphertext,0,get_byte(ciphertext,0)#1) WHERE message_id="+ack.messageId());
            assertTrue(gateway.history(group,null,30).join().get(0).text().startsWith("[Không thể giải mã"));
        } finally {gateway.close();uiSession.clear();heartbeat.close();}
    }
}
