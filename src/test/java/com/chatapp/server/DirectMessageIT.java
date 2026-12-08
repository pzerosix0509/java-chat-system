package com.chatapp.server;

import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.MessageDao;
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

/** Real PostgreSQL transactions and TCP clients; each case owns an isolated schema. */
class DirectMessageIT {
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
            execute(Files.readString(Path.of("database/sql/schema",file)));
        db = new DbUtil(new DatabaseConfig(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                username,password,"org.postgresql.Driver",8));
        chat = new ChatService(db);
        startServer();
    }

    private void startServer() throws Exception {
        var router = new MessageRouter();
        var auth = new AccountAuthService(db,new PasswordHasher("argon2id"));
        var sessions = auth.registerHandlers(router,Duration.ofMinutes(5),Clock.systemUTC());
        new DirectMessageHandler(chat,sessions).registerHandlers(router);
        new BlockHandler(auth,new BlockService(db),sessions).registerHandlers(router);
        new SpamReportHandler(auth,new SpamReportService(db)).registerHandlers(router);
        var listener = new ServerSocket(0,16,InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        server = new ChatServer(listener,router);
        serving = CompletableFuture.runAsync(() -> {
            try { server.serve(); } catch (Exception e) { throw new CompletionException(e); }
        });
    }

    @AfterEach void stop() throws Exception {
        clients.forEach(ChatClient::close);
        if (server != null) server.close();
        if (serving != null) serving.get(10,TimeUnit.SECONDS);
        if (db != null) db.close();
        if (fixture != null) {
            if (!fixture.getAutoCommit()) { fixture.rollback(); fixture.setAutoCommit(true); }
            execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            fixture.close();
        }
    }

    private ChatClient wire() throws Exception {
        var wire = new ChatClient("127.0.0.1",port,TIMEOUT);
        clients.add(wire);
        return wire;
    }

    private User register(String name) throws Exception {
        var wire = wire();
        var result = request(wire,"AUTH_REGISTER",Protocol.object().put("username",name).put("fullName",name)
                .put("email",name+"@example.test").put("password","ChatTest@2026"));
        return new User(result.path("userId").asLong(),result.path("sessionToken").asText(),wire);
    }

    private User resume(User user) throws Exception {
        var wire=wire();
        request(wire,"AUTH_RESUME",Protocol.object().put("sessionToken",user.token()));
        return new User(user.id(),user.token(),wire);
    }

    private JsonNode request(ChatClient wire,String type,ObjectNode payload) {
        return wire.request(type,payload,TIMEOUT).join().path("result");
    }
    private long open(User a,User b) {
        return request(a.wire(),"CHAT_OPEN",Protocol.object().put("userId",b.id())).path("conversationId").asLong();
    }
    private ObjectNode sendPayload(long conversation,String key,String text) {
        return Protocol.object().put("conversationId",conversation).put("clientMessageId",key).put("text",text);
    }
    private JsonNode send(User user,long conversation,String key,String text) {
        return request(user.wire(),"CHAT_SEND",sendPayload(conversation,key,text));
    }
    private String failure(Runnable request) {
        var error=assertThrows(CompletionException.class,request::run);
        return assertInstanceOf(Protocol.Failure.class,error.getCause()).code();
    }
    private void execute(String sql) throws Exception { try(var q=fixture.createStatement()){q.execute(sql);} }
    private long count(String sql) throws Exception {
        try(var q=fixture.createStatement();var rows=q.executeQuery(sql)){assertTrue(rows.next());return rows.getLong(1);}
    }

    @Test void adminReviewsRealSpamReportsAndRevokesTargetSession() throws Exception {
        execute(Files.readString(Path.of("database/sql/schema/50_reports_and_llm.sql")));
        var a = register("alice");
        var b = register("bravo");
        var c = register("charlie");
        var admin = loginAdmin("reviewer");
        var admin2 = loginAdmin("secondreviewer");
        long chatId = open(a, b);
        long messageId = send(b, chatId, "spam-evidence", "evidence text").path("messageId").asLong();
        assertTrue(messageId > 0);
        long id = request(a.wire(), "REPORT_CREATE", Protocol.object()
            .put("reportedUserId", b.id()).put("messageId", messageId)
            .put("reason", "SPAM").put("details", "Repeated unsolicited messages")).path("reportId").asLong();
        long dismissId = request(b.wire(), "REPORT_CREATE", Protocol.object()
            .put("reportedUsername", "alice")).path("reportId").asLong();
        long deletedMessage = send(b, chatId, "deleted-spam-evidence", "Deleted message").path("messageId").asLong();
        execute("UPDATE messages SET deleted_at=clock_timestamp() WHERE message_id=" + deletedMessage);
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", Protocol.object()
            .put("reportedUserId", b.id()).put("messageId", deletedMessage))));

        var anonymous = wire();
        assertEquals("INVALID_SESSION", failure(() -> request(anonymous, "ADMIN_LIST_SPAM_REPORTS", Protocol.object())));
        assertEquals("FORBIDDEN", failure(() -> request(a.wire(), "ADMIN_GET_SPAM_REPORT",
            Protocol.object().put("reportId", id))));
        var lock = Protocol.object().put("reportId", id).put("decision", "LOCK")
            .put("duration", "24_HOURS").put("reason", "Verified spam");
        assertEquals("FORBIDDEN", failure(() -> request(a.wire(), "ADMIN_REVIEW_SPAM_REPORT", lock)));
        assertEquals("VALIDATION", failure(() -> request(admin, "ADMIN_REVIEW_SPAM_REPORT", lock.deepCopy()
            .put("reviewedBy", a.id()).put("reportedUserId", c.id()))));
        assertEquals("VALIDATION", failure(() -> request(admin, "ADMIN_LIST_SPAM_REPORTS",
            Protocol.object().put("from","2020-01-02T00:00:00Z").put("to","2020-01-01T00:00:00Z"))));
        assertEquals("NOT_FOUND", failure(() -> request(admin, "ADMIN_GET_SPAM_REPORT",
            Protocol.object().put("reportId", Long.MAX_VALUE))));
        assertEquals(2, count("SELECT count(*) FROM spam_reports WHERE reviewed_by IS NULL"));

        execute("UPDATE spam_reports SET created_at=CASE WHEN report_id=" + id
            + " THEN '2020-01-01T00:00:00Z'::timestamptz ELSE '2020-01-02T00:00:00Z'::timestamptz END");
        assertEquals(id, request(admin, "ADMIN_LIST_SPAM_REPORTS", Protocol.object()
            .put("from","2020-01-01T00:00:00Z").put("to","2020-01-02T00:00:00Z")
            .put("keyword"," BRAVO ").put("status","OPEN")).at("/items/0/report_id").asLong());
        assertEquals(id, request(admin, "ADMIN_LIST_SPAM_REPORTS", Protocol.object()
            .put("sort","OLDEST")).at("/items/0/report_id").asLong());
        for (String order : List.of("NEWEST", "USERNAME")) {
            assertEquals(dismissId, request(admin, "ADMIN_LIST_SPAM_REPORTS", Protocol.object()
                .put("sort", order)).at("/items/0/report_id").asLong());
        }
        assertTrue(request(admin, "ADMIN_LIST_SPAM_REPORTS", Protocol.object().put("keyword", "unmatched"))
            .path("items").isEmpty());

        var detail = request(admin, "ADMIN_GET_SPAM_REPORT", Protocol.object().put("reportId", id));
        assertEquals(messageId, detail.path("message_id").asLong());
        assertEquals("DIRECT", detail.path("conversation_type").asText());
        assertEquals("Repeated unsolicited messages", detail.path("details").asText());
        assertFalse(detail.has("body_text"));
        assertFalse(detail.has("ciphertext"));

        var dismiss = Protocol.object().put("reportId", dismissId).put("decision", "DISMISS");
        var left = CompletableFuture.supplyAsync(() -> reviewOutcome(admin, dismiss));
        var right = CompletableFuture.supplyAsync(() -> reviewOutcome(admin2, dismiss));
        assertEquals(Set.of("DISMISSED", "CONFLICT"), Set.of(left.join(), right.join()));
        assertTrue(send(a, chatId, "still-active", "still active").path("messageId").asLong() > 0);

        // Force the audit write to fail after the shared account lock runs.
        execute("ALTER TABLE spam_reports ADD CONSTRAINT test_reject_action CHECK(status <> 'ACTIONED')");
        assertEquals("DATABASE_ERROR", failure(() -> request(admin, "ADMIN_REVIEW_SPAM_REPORT", lock)));
        assertEquals(1, count("SELECT count(*) FROM spam_reports WHERE report_id=" + id + " AND status='OPEN' AND reviewed_by IS NULL"));
        assertEquals(1, count("SELECT count(*) FROM users WHERE user_id=" + b.id() + " AND status='ACTIVE'"));
        assertTrue(send(b, chatId, "rollback-kept-session", "still active").path("messageId").asLong() > 0);
        execute("ALTER TABLE spam_reports DROP CONSTRAINT test_reject_action");
        var revoked = new CompletableFuture<Void>();
        b.wire().onEvent(packet -> {
            if ("SESSION_REVOKED".equals(packet.path("event").asText())) revoked.complete(null);
        });
        var result = request(admin, "ADMIN_REVIEW_SPAM_REPORT", lock);
        assertEquals("ACTIONED", result.path("status").asText());
        assertEquals("reviewer", result.path("reviewer_username").asText());
        assertFalse(result.path("reviewed_at").isNull());
        assertEquals("LOCKED", result.path("accused_status").asText());
        assertNotNull(result.path("locked_until").textValue());
        assertEquals(messageId, result.path("message_id").asLong());
        revoked.get(5, TimeUnit.SECONDS);
        assertThrows(CompletionException.class, () -> send(b, chatId, "revoked-spam", "blocked"));
        var newLogin = wire();
        assertEquals("ACCOUNT_LOCKED", failure(() -> request(newLogin, "AUTH_LOGIN",
            Protocol.object().put("identifier","bravo").put("password","ChatTest@2026").put("role","USER"))));
        assertEquals(1, count("SELECT count(*) FROM messages WHERE message_id=" + messageId));
        assertEquals(0, count("SELECT count(*) FROM users WHERE user_id=" + c.id() + " AND status='LOCKED'"));
    }

    private ChatClient loginAdmin(String username) throws Exception {
        var account = register(username);
        execute("UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_code='ADMIN') WHERE user_id=" + account.id());
        var admin = wire();
        request(admin, "AUTH_LOGIN", Protocol.object().put("identifier", username)
            .put("password", "ChatTest@2026").put("role", "ADMIN"));
        return admin;
    }

    private String reviewOutcome(ChatClient admin, ObjectNode decision) {
        try {
            return request(admin, "ADMIN_REVIEW_SPAM_REPORT", decision.deepCopy()).path("status").asText();
        } catch (CompletionException error) {
            return assertInstanceOf(Protocol.Failure.class, error.getCause()).code();
        }
    }

    @Test void onlineAckIsCommittedSenderCannotBeForgedAndRetryIsUnique() throws Exception {
        var a=register("alice"); var b=register("bravo");
        long id=open(a,b);
        assertEquals(id,open(b,a));
        var events=new LinkedBlockingQueue<JsonNode>();
        b.wire().onEvent(event->{if(event.path("event").asText().equals("CHAT_MESSAGE"))events.add(event.path("payload"));});
        var ack=request(a.wire(),"CHAT_SEND",sendPayload(id,"key-1","hello").put("senderId",b.id()));
        assertEquals(a.id(),ack.path("senderId").asLong());
        assertTrue(ack.path("messageId").asLong()>0);
        assertDoesNotThrow(()->Instant.parse(ack.path("createdAt").asText()));
        assertEquals(1,count("SELECT count(*) FROM messages"),"ACK implies independently visible committed row");
        assertEquals(ack,events.poll(5,TimeUnit.SECONDS));
        assertEquals(ack,send(a,id,"key-1","hello"));
        assertEquals("IDEMPOTENCY_CONFLICT",failure(()->send(a,id,"key-1","changed")));
        send(b,id,"key-1","other sender may reuse key");
        assertEquals(2,count("SELECT count(*) FROM messages"));
    }

    @Test void offlineMessagesSurviveServerRestartAndCursorSyncReturnsEveryRow() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        b.wire().close();
        var expected=new ArrayList<Long>();
        for(int i=0;i<25;i++)expected.add(send(a,id,"offline-"+i,"message "+i).path("messageId").asLong());
        server.close();serving.get(10,TimeUnit.SECONDS);startServer();
        var backWire=wire();
        var login=request(backWire,"AUTH_LOGIN",Protocol.object().put("identifier","bravo").put("password","ChatTest@2026").put("role","USER"));
        var back=new User(login.path("userId").asLong(),login.path("sessionToken").asText(),backWire);
        var sender=resume(a);
        var inbox=request(back.wire(),"CHAT_LIST",Protocol.object()).path("conversations");
        assertEquals(1,inbox.size());assertEquals(id,inbox.get(0).path("conversationId").asLong());
        var actual=new ArrayList<Long>();Long cursor=null;
        while(true){
            var payload=Protocol.object().put("conversationId",id).put("limit",7);
            if(cursor!=null)payload.put("afterMessageId",cursor);
            var page=request(back.wire(),"CHAT_SYNC",payload).path("messages");
            if(page.isEmpty())break;
            page.forEach(row->actual.add(row.path("messageId").asLong()));cursor=actual.getLast();
        }
        assertEquals(expected,actual);
        assertEquals(expected.getFirst(),send(sender,id,"offline-0","message 0").path("messageId").asLong());
        assertEquals(25,count("SELECT count(*) FROM messages"));
        var history=request(back.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",id).put("limit",100)).path("messages");
        assertEquals(25,history.size());
    }

    @Test void concurrentOpensAndRetriesHaveOneConversationAndOneMessage() throws Exception {
        var a=register("alice");var b=register("bravo");
        var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var tasks=new ArrayList<Future<Long>>();
            for(int i=0;i<12;i++){
                var actor=i%2==0?a:b;var other=i%2==0?b:a;
                tasks.add(pool.submit(()->{start.await();return chat.open(actor.id(),SessionCredential.key(actor.token()),other.id());}));
            }
            start.countDown();var ids=new HashSet<Long>();for(var task:tasks)ids.add(task.get(10,TimeUnit.SECONDS));
            assertEquals(1,ids.size());long id=ids.iterator().next();
            var sends=new ArrayList<Future<Long>>();
            for(int i=0;i<12;i++)sends.add(pool.submit(()->chat.send(a.id(),SessionCredential.key(a.token()),id,"retry","hello").message().messageId()));
            var messageIds=new HashSet<Long>();for(var task:sends)messageIds.add(task.get(10,TimeUnit.SECONDS));
            assertEquals(1,messageIds.size());
        }
        assertEquals(1,count("SELECT count(*) FROM conversations"));
        assertEquals(2,count("SELECT count(*) FROM conversation_members"));
        assertEquals(1,count("SELECT count(*) FROM messages"));
    }

    @Test void outsidersLeftMembersBlocksAndInactiveUsersCannotReadOrSend() throws Exception {
        var a=register("alice");var b=register("bravo");var c=register("charlie");long id=open(a,b);
        var history=Protocol.object().put("conversationId",id);
        assertEquals("FORBIDDEN",failure(()->send(c,id,"x","outsider")));
        assertEquals("FORBIDDEN",failure(()->request(c.wire(),"CHAT_HISTORY",history)));
        try(var stranger=wire()) {assertEquals("INVALID_SESSION",failure(()->request(stranger,"CHAT_SEND",sendPayload(id,"x","no auth"))));}
        assertEquals("FORBIDDEN",failure(()->open(a,a)));
        assertEquals("FORBIDDEN",failure(()->request(a.wire(),"CHAT_OPEN",Protocol.object().put("userId",999999))));
        for(boolean reverse:new boolean[]{false,true}){
            var blocker=reverse?b:a;var blocked=reverse?a:b;
            request(blocker.wire(),"BLOCK_ADD",Protocol.object().put("userId",blocked.id()));
            assertEquals("BLOCKED",failure(()->send(a,id,"blocked","x")));
            assertEquals("BLOCKED",failure(()->request(b.wire(),"CHAT_HISTORY",history)));
            assertTrue(request(a.wire(),"CHAT_LIST",Protocol.object()).path("conversations").isEmpty());
            request(blocker.wire(),"BLOCK_REMOVE",Protocol.object().put("userId",blocked.id()));
        }
        execute("UPDATE conversation_members SET left_at=now() WHERE user_id="+b.id());
        assertEquals("FORBIDDEN",failure(()->send(a,id,"left","x")));
        assertEquals("FORBIDDEN",failure(()->open(a,b)));
        assertEquals("FORBIDDEN",failure(()->request(b.wire(),"CHAT_HISTORY",history)));
        execute("UPDATE conversation_members SET left_at=NULL");
        execute("UPDATE users SET status='LOCKED' WHERE user_id="+b.id());
        assertEquals("FORBIDDEN",failure(()->send(a,id,"locked","x")));
        execute("UPDATE users SET status='DELETED',deleted_at=now() WHERE user_id="+b.id());
        assertEquals("FORBIDDEN",failure(()->request(a.wire(),"CHAT_HISTORY",history)));
        assertEquals(0,count("SELECT count(*) FROM messages"));
    }

    @Test void missingMembershipRolesAndExpiredOrAdminSessionsAreRejectedInsideTransaction() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        var key=SessionCredential.key(a.token());
        execute("DELETE FROM conversation_members WHERE user_id="+b.id());
        assertEquals("FORBIDDEN",assertThrows(MessageDao.Rejected.class,()->chat.send(a.id(),key,id,"missing","x")).code);
        execute("INSERT INTO conversation_members(conversation_id,user_id,added_by) VALUES ("+id+","+b.id()+","+a.id()+")");
        execute("DELETE FROM user_roles WHERE user_id="+b.id());
        assertEquals("FORBIDDEN",assertThrows(MessageDao.Rejected.class,()->chat.history(a.id(),key,id,null,1,false)).code);
        execute("INSERT INTO user_roles(user_id,role_id) SELECT "+b.id()+",role_id FROM roles WHERE role_code='USER'");
        execute("UPDATE user_sessions SET login_role='ADMIN' WHERE user_id="+a.id());
        assertEquals("INVALID_SESSION",assertThrows(MessageDao.Rejected.class,()->chat.send(a.id(),key,id,"admin","x")).code);
        execute("UPDATE user_sessions SET login_role='USER',started_at=now()-interval '13 hours' WHERE user_id="+a.id());
        assertEquals("INVALID_SESSION",assertThrows(MessageDao.Rejected.class,()->chat.history(a.id(),key,id,null,1,true)).code);
        assertEquals("FORBIDDEN",assertThrows(MessageDao.Rejected.class,()->chat.open(-1,key,b.id())).code);
        assertEquals("FORBIDDEN",assertThrows(MessageDao.Rejected.class,()->chat.open(a.id(),key,0)).code);
        assertEquals(0,count("SELECT count(*) FROM messages"));
    }

    @Test void simultaneousOppositeDirectionSendsHaveMonotonicCommittedCursors() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=new ArrayList<Future<MessageDao.Row>>();
            for(int i=0;i<20;i++) {
                var actor=i%2==0?a:b;String key="concurrent-"+i;
                futures.add(pool.submit(()->chat.send(actor.id(),SessionCredential.key(actor.token()),id,key,key).message()));
            }
            var acknowledged=new HashSet<Long>();
            for(var f:futures)acknowledged.add(f.get(10,TimeUnit.SECONDS).messageId());
            var rows=chat.history(b.id(),SessionCredential.key(b.token()),id,null,100,true);
            assertEquals(20,acknowledged.size());
            assertEquals(acknowledged,new HashSet<>(rows.stream().map(MessageDao.Row::messageId).toList()));
            for(int i=1;i<rows.size();i++) {
                assertTrue(rows.get(i).messageId()>rows.get(i-1).messageId());
                assertFalse(rows.get(i).createdAt().isBefore(rows.get(i-1).createdAt()));
            }
        }
    }

    @Test void staleSessionIsRecheckedAfterWaitingForWriteLock() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        fixture.setAutoCommit(false);
        execute("UPDATE users SET full_name='lock held' WHERE user_id="+a.id());
        var future=CompletableFuture.supplyAsync(()->{
            try {chat.send(a.id(),SessionCredential.key(a.token()),id,"stale","x");return "OK";}
            catch(Exception e){return ((MessageDao.Rejected)e).code;}
        });
        // Prove the request is actually waiting; no timing-only sleep race.
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (count("""
                SELECT count(*) FROM pg_stat_activity
                WHERE wait_event_type = 'Lock' AND pg_backend_pid() = ANY(pg_blocking_pids(pid))
                """) == 0) {
            assertTrue(System.nanoTime()<deadline,"send should wait on user lock");
            execute("SELECT pg_stat_clear_snapshot()");
            Thread.sleep(10);
        }
        execute("UPDATE user_sessions SET ended_at=clock_timestamp() WHERE user_id="+a.id());
        fixture.commit();fixture.setAutoCommit(true);
        assertEquals("INVALID_SESSION",future.get(10,TimeUnit.SECONDS));
        assertEquals(0,count("SELECT count(*) FROM messages"));
    }

    @Test void commitFailureProducesNoAckNoEventAndNoRow() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        var events=new LinkedBlockingQueue<JsonNode>();
        b.wire().onEvent(e->{if(e.path("event").asText().equals("CHAT_MESSAGE"))events.add(e);});
        execute("CREATE FUNCTION reject_message() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'injected commit failure'; END $$");
        execute("CREATE CONSTRAINT TRIGGER reject_commit AFTER INSERT ON messages DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION reject_message()");
        assertEquals("DATABASE",failure(()->send(a,id,"commit","hello")));
        assertEquals(0,count("SELECT count(*) FROM messages"));
        assertNull(events.poll(200,TimeUnit.MILLISECONDS));
        execute("DROP TRIGGER reject_commit ON messages");
        send(a,id,"commit","hello");assertEquals(1,count("SELECT count(*) FROM messages"));
    }

    @Test void pagingUsesTimeAndIdEvenWithTiesNonMonotonicIdsAndNewInserts() throws Exception {
        var a=register("alice");var b=register("bravo");var c=register("charlie");long id=open(a,b);
        long first=send(a,id,"one","1").path("messageId").asLong();
        long second=send(a,id,"two","2").path("messageId").asLong();
        long third=send(a,id,"three","3").path("messageId").asLong();
        execute("UPDATE messages SET created_at='2020-01-02' WHERE message_id="+first);
        execute("UPDATE messages SET created_at='2020-01-01' WHERE message_id IN ("+second+","+third+")");
        var latest=request(b.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",id).put("limit",2));
        assertEquals(third,latest.path("messages").get(0).path("messageId").asLong());
        assertEquals(first,latest.path("messages").get(1).path("messageId").asLong());
        send(a,id,"new","insert between pages");
        var older=request(b.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",id).put("beforeMessageId",third).put("limit",2));
        assertEquals(1,older.path("messages").size());assertEquals(second,older.path("messages").get(0).path("messageId").asLong());
        long other=open(a,c);long foreign=send(a,other,"foreign","x").path("messageId").asLong();
        assertEquals("INVALID_CURSOR",failure(()->request(b.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",id).put("beforeMessageId",foreign))));
        assertEquals("IDEMPOTENCY_CONFLICT",failure(()->send(a,other,"one","1")));
        assertEquals("VALIDATION",failure(()->send(a,id,"empty","  ")));
        assertEquals("VALIDATION",failure(()->send(a,id,"long","x".repeat(4001))));
        send(a,id,"boundary","x".repeat(4000));
    }

    @Test void productionClientGatewayUsesAuthenticatedTransportAndReconnectCatchup() throws Exception {
        var a=register("alice");var b=register("bravo");
        var session=com.chatapp.user.session.UserSession.instance();
        var transport=new com.chatapp.common.network.HeartbeatTask(b.wire(),"127.0.0.1",port,b.token(),TIMEOUT,1);
        session.set(new com.chatapp.user.auth.AuthResult(b.token(),b.id(),"bravo","Bravo","USER"));
        session.attach(transport);
        try(var gateway=new com.chatapp.user.chat.ChatClientChatGateway()) {
            var clientService=new com.chatapp.user.service.ChatService(transport);
            long id=clientService.open(a.id()).join();
            var conversations=clientService.list(null).join();
            assertEquals(1,conversations.size());
            assertEquals("@alice",conversations.getFirst().toString());
            assertTrue(clientService.list(id).join().isEmpty());
            var received=new LinkedBlockingQueue<com.chatapp.user.model.ChatMessageView>();
            gateway.onMessage(received::add);
            var ack=send(a,id,"adapter","  exact text  ");
            var event=received.poll(5,TimeUnit.SECONDS);
            assertNotNull(event);assertEquals("  exact text  ",event.text());
            assertEquals(ack.path("messageId").asLong(),event.messageId());
            assertEquals("  exact text  ",gateway.history(id,null,20).join().getFirst().text());
            assertEquals(1,gateway.sync(id,null,100).join().size());
            assertTrue(gateway.history(id,event.messageId(),20).join().isEmpty());
            assertThrows(CompletionException.class,()->gateway.send("invalid",id," ").join());
            var own=gateway.send("client-send",id,"reply").join();
            assertTrue(own.messageId()>event.messageId());
            var reconnected=new CompletableFuture<Void>();
            gateway.onReconnect(()->reconnected.complete(null));
            b.wire().close();
            send(a,id,"during-disconnect","catch me");
            reconnected.get(15,TimeUnit.SECONDS);
            var catchup=gateway.sync(id,event.messageId(),100).join();
            assertEquals(2,catchup.size());
            assertEquals("catch me",catchup.getLast().text());
        } finally { session.clear(); }
    }

    @Test void longMessagesRemainPageableWithinWireLimit() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);
        String text="あ".repeat(4000);
        for(int i=0;i<20;i++)send(a,id,"large-"+i,text);
        for(String type:List.of("CHAT_SYNC","CHAT_HISTORY")) {
            Long cursor=null;var seen=new HashSet<Long>();
            while(true) {
                var payload=Protocol.object().put("conversationId",id).put("limit",100);
                if(cursor!=null)payload.put(type.equals("CHAT_SYNC")?"afterMessageId":"beforeMessageId",cursor);
                var result=request(b.wire(),type,payload);var page=result.path("messages");
                if(page.isEmpty())break;
                assertTrue(page.size()<20,"large page must be bounded by frame bytes");
                page.forEach(row->{assertTrue(seen.add(row.path("messageId").asLong()));assertEquals(text,row.path("text").asText());});
                cursor=result.path("nextCursor").asLong();
            }
            assertEquals(20,seen.size());
        }
    }

    @Test void migrationPreservesLegacyRowsAndUniqueConstraintSurvivesReplay() throws Exception {
        var a=register("alice");var b=register("bravo");long id=open(a,b);send(a,id,"legacy","hello");
        execute("ALTER TABLE messages DROP COLUMN client_message_id");
        String migration=Files.readString(Path.of("script/migrations/005_direct_message_idempotency.sql"));
        execute(migration);execute(migration);
        assertEquals(1,count("SELECT count(*) FROM messages WHERE client_message_id IS NULL"));
        send(a,id,"new","new");
        assertThrows(SQLException.class,()->execute("INSERT INTO messages(conversation_id,sender_id,client_message_id,body_text) VALUES ("+id+","+a.id()+",'new','duplicate')"));
        assertEquals(2,count("SELECT count(*) FROM messages"));
    }

    private JsonNode search(User user, Long conversation, String term, Long before, int limit) {
        var payload=Protocol.object().put("term",term).put("limit",limit);
        if(conversation!=null) payload.put("conversationId",conversation);
        if(before!=null) payload.put("beforeMessageId",before);
        return request(user.wire(),"CHAT_SEARCH",payload).path("messages");
    }
    private JsonNode history(User user,long conversation) {
        return request(user.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",conversation).put("limit",100)).path("messages");
    }
    private void hide(User user,long conversation,long... ids) {
        var payload=Protocol.object().put("conversationId",conversation);
        var array=payload.putArray("messageIds"); for(long id:ids) array.add(id);
        request(user.wire(),"CHAT_HIDE",payload);
    }

    @Test void hiddenAndClearedHistoryRemainPrivateAfterNewLogin() throws Exception {
        var a=register("alpha"); var b=register("bravo"); long id=open(a,b);
        long first=send(a,id,"one","needle one").path("messageId").asLong();
        long second=send(b,id,"two","needle two").path("messageId").asLong();
        long third=send(a,id,"three","needle three").path("messageId").asLong();
        hide(a,id,first); hide(a,id,second,third); hide(a,id,first);
        assertEquals(0,history(a,id).size()); assertEquals(3,history(b,id).size());
        assertEquals(0,search(a,null,"needle",null,100).size());
        assertEquals(3,search(b,null,"needle",null,100).size());
        var fresh=wire();
        request(fresh,"AUTH_LOGIN",Protocol.object().put("identifier","alpha").put("password","ChatTest@2026").put("role","USER"));
        var logged=new User(a.id(),"",fresh);
        assertEquals(0,history(logged,id).size());
        send(b,id,"four","needle four");
        assertEquals(1,history(logged,id).size());
        request(logged.wire(),"CHAT_CLEAR",Protocol.object().put("conversationId",id));
        assertEquals(0,history(logged,id).size()); assertEquals(4,history(b,id).size());
        assertEquals(0,search(logged,id,"needle",null,20).size());
        assertEquals(0,request(logged.wire(),"CHAT_SYNC",Protocol.object().put("conversationId",id)).path("messages").size());
        send(b,id,"five","needle five");
        assertEquals(1,history(logged,id).size());
        assertEquals(1,search(logged,id,"needle",null,20).size());
        assertEquals(5,history(b,id).size());
    }

    @Test void literalSearchPaginationAndMembershipAreEnforced() throws Exception {
        var a=register("alpha"); var b=register("bravo"); var c=register("charlie");
        long ab=open(a,b), ac=open(a,c), bc=open(b,c);
        long first=send(a,ab,"one","Hello 100%_ ' Việt").path("messageId").asLong();
        long second=send(a,ac,"two","HELLO 100%_ ' Việt").path("messageId").asLong();
        send(b,bc,"private","Hello secret");
        send(b,ab,"other","100abc");
        assertEquals(2,search(a,null,"ello",null,100).size());
        assertEquals(1,search(a,ab,"ELLO",null,100).size());
        assertEquals(2,search(a,null,"%_ '",null,100).size());
        assertEquals(0,search(a,null,"' OR 1=1 --",null,100).size());
        assertEquals(second,search(a,null,"hello",null,1).get(0).path("messageId").asLong());
        assertEquals(first,search(a,null,"hello",second,1).get(0).path("messageId").asLong());
        assertEquals(0,search(a,null,"hello",first,1).size());
        assertEquals("FORBIDDEN",failure(()->search(a,bc,"secret",null,20)));
        assertEquals("FORBIDDEN",failure(()->hide(c,ab,first)));
        assertEquals("FORBIDDEN",failure(()->hide(a,ab,first,second)));
        assertEquals(0,count("SELECT count(*) FROM message_hidden_for"),"mixed batch must not partly hide");
        assertEquals("FORBIDDEN",failure(()->request(c.wire(),"CHAT_CLEAR",Protocol.object().put("conversationId",ab))));
        hide(a,ab,first);
        // A now-hidden cursor can still advance history without exposing that row.
        assertEquals(0,request(a.wire(),"CHAT_HISTORY",Protocol.object().put("conversationId",ab).put("beforeMessageId",first)).path("messages").size());
        assertEquals(1,search(a,null,"hello",null,100).size());
        execute("UPDATE conversation_members SET left_at=clock_timestamp() WHERE conversation_id="+ac+" AND user_id="+a.id());
        assertEquals(0,search(a,null,"hello",null,100).size());
        assertEquals("FORBIDDEN",failure(()->search(a,ac,"hello",null,20)));
    }


    @Test void productionSearchJumpsBeyondCurrentPageAndHideRefreshes() throws Exception {
        var a=register("alpha"); var b=register("bravo"); long id=open(a,b);
        long target=send(a,id,"target","find this old target").path("messageId").asLong();
        for(int n=0;n<45;n++) send(a,id,"new-"+n,"new message "+n);
        var session=com.chatapp.user.session.UserSession.instance();
        var transport=new com.chatapp.common.network.HeartbeatTask(b.wire(),"127.0.0.1",port,b.token(),TIMEOUT,1);
        session.set(new com.chatapp.user.auth.AuthResult(b.token(),b.id(),"bravo","Bravo","USER"));
        session.attach(transport);
        try(var gateway=new com.chatapp.user.chat.ChatClientChatGateway()) {
            var found=gateway.search(null,"old target",null,20).get(10,TimeUnit.SECONDS);
            assertEquals(1,found.size()); assertEquals(id,found.getFirst().conversationId());
            assertEquals(target,found.getFirst().messageId());
            var presenter=new com.chatapp.user.chat.ConversationPresenter(gateway,Runnable::run,b::id);
            var loaded=new CountDownLatch(1);
            presenter.addListener((event,message)->{if(event==com.chatapp.user.chat.ConversationPresenter.Event.HISTORY)loaded.countDown();});
            presenter.openConversation(id);
            assertTrue(loaded.await(10,TimeUnit.SECONDS));
            assertEquals(20,presenter.messages().size());
            assertTrue(presenter.messages().stream().noneMatch(row->row.messageId()==target));
            int index=presenter.jumpToMessage(target).get(10,TimeUnit.SECONDS);
            assertEquals(target,presenter.messages().get(index).messageId());
            gateway.hide(id,List.of(target)).get(10,TimeUnit.SECONDS);
            assertTrue(gateway.search(id,"old target",null,20).join().isEmpty());
            presenter.openConversation(id);
            assertEquals(-1,presenter.jumpToMessage(target).get(10,TimeUnit.SECONDS));
            gateway.clear(id).get(10,TimeUnit.SECONDS);
            assertTrue(gateway.history(id,null,20).join().isEmpty());
            assertTrue(gateway.search(null,"message",null,20).join().isEmpty());
            assertEquals(46,history(a,id).size());
            presenter.detach();
        } finally { session.clear(); }
    }

    @Test void clearHistorySurvivesFreshLoginWithoutDeletingPeerCopy() throws Exception {
        var a=register("alpha"); var b=register("bravo"); long id=open(a,b);
        send(a,id,"before-a","needle before A");
        send(b,id,"before-b","needle before B");
        request(a.wire(),"CHAT_CLEAR",Protocol.object().put("conversationId",id));
        a.wire().close();
        var fresh=wire();
        request(fresh,"AUTH_LOGIN",Protocol.object().put("identifier","alpha")
                .put("password","ChatTest@2026").put("role","USER"));
        var logged=new User(a.id(),"",fresh);
        assertEquals(0,history(logged,id).size());
        assertEquals(0,search(logged,id,"needle",null,20).size());
        assertEquals(0,search(logged,null,"needle",null,20).size());
        assertEquals(0,request(fresh,"CHAT_SYNC",Protocol.object().put("conversationId",id)).path("messages").size());
        assertEquals(2,history(b,id).size());
        assertEquals(2,search(b,id,"needle",null,20).size());
        assertEquals(2,count("SELECT count(*) FROM messages"));
        var next=send(b,id,"after-clear","needle after clear");
        var visible=history(logged,id);
        assertEquals(1,visible.size());
        assertEquals(next.path("messageId").asLong(),visible.get(0).path("messageId").asLong());
        assertEquals(1,search(logged,null,"needle",null,20).size());
        assertEquals(1,request(fresh,"CHAT_SYNC",Protocol.object().put("conversationId",id)).path("messages").size());
        assertEquals(3,history(b,id).size());
    }
}
