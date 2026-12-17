package com.chatapp.server;

import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.llm.LlmLimits;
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
class SecurityAuditIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final String schema = "chat_" + UUID.randomUUID().toString().replace("-", "");
    private final List<ChatClient> clients = new ArrayList<>();
    private Connection fixture;
    private DbUtil db;
    private ChatService chat;
    private ChatServer server;
    private CompletableFuture<Void> serving;
    private int port;
    private com.chatapp.common.config.AppConfig.Llm llmConfig = new com.chatapp.common.config.AppConfig.Llm(false, "test", "https://example.test", "test", "", 5);
    private record User(long id, String token, ChatClient wire) { }

    @BeforeEach void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        String username = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String password = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        fixture = DriverManager.getConnection(url, username, password);
        execute("CREATE SCHEMA " + schema);
        fixture.setSchema(schema);
        for (String file : new String[]{"00_database.sql","10_users_auth.sql","20_social.sql","30_conversations.sql","40_messages.sql","50_reports_and_llm.sql"})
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
        new DirectMessageHandler(chat, sessions).registerHandlers(router);
        new GroupMessageHandler(chat, sessions).registerHandlers(router);
        new GroupKeyHandler(new GroupKeyService(db), sessions).registerHandlers(router);
        new SpamReportHandler(auth, new SpamReportService(db)).registerHandlers(router);
        new SearchHandler(auth, new SearchService(db)).registerHandlers(router);
        new BlockHandler(auth, new BlockService(db), sessions).registerHandlers(router);
        var friendships = new FriendshipService(db);
        new FriendshipHandler(auth, friendships, sessions).registerHandlers(router);
        new UserProfileHandler(auth, db, friendships).registerHandlers(router);
        new LlmHandler(auth, new LlmService(db, llmConfig)).registerHandlers(router);
        var listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        server = new ChatServer(listener, router);
        serving = CompletableFuture.runAsync(() -> {
            try { server.serve(); } catch (Exception e) { throw new CompletionException(e); }
        });
    }

    @AfterEach void stop() throws Exception {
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

    @Test void formerMemberCannotReportNewGroupMessages() throws Exception {
        var a = register("alice"); var b = register("bobby");
        long group = createGroup(a, "audit", "bobby");
        request(a.wire(), "GROUP_REMOVE_MEMBER", Protocol.object().put("conversationId", group).put("userId", b.id()));
        long message = request(a.wire(), "CHAT_SEND", Protocol.object().put("conversationId", group)
            .put("clientMessageId", "after-removal").put("text", "private after removal")).path("messageId").asLong();
        assertEquals("VALIDATION", failure(() -> request(b.wire(), "REPORT_CREATE",
            Protocol.object().put("reportedUserId", a.id()).put("messageId", message))));
        assertEquals(0, count("SELECT count(*) FROM spam_reports"));
    }

    @Test void everyAdminRequestRejectsUserAndAnonymousBeforeReadingPayload() throws Exception {
        var user = register("alice"); var anonymous = wire();
        for (var type : com.chatapp.common.network.DomainRequest.values()) {
            if (!type.name().startsWith("ADMIN_")) continue;
            assertEquals("FORBIDDEN", failure(() -> request(user.wire(), type.name(), Protocol.object())), type.name());
            assertEquals("INVALID_SESSION", failure(() -> request(anonymous, type.name(), Protocol.object())), type.name());
        }
        assertEquals(1, count("SELECT count(*) FROM users"));
    }

    @Test void anonymousCannotEnterAnyRegisteredDomain() throws Exception {
        var anonymous = wire();
        for (var type : com.chatapp.common.network.DomainRequest.values()) {
            if (Set.of("AUTH_LOGIN", "AUTH_REGISTER", "AUTH_LOGOUT", "AUTH_RESET_REQUEST", "AUTH_RESET_CONFIRM", "USER_GET").contains(type.name())) continue;
            String code = failure(() -> request(anonymous, type.name(), Protocol.object()));
            assertEquals("INVALID_SESSION", code, type.name());
        }
    }

    @Test void reporterAndProfileIdentityComeFromSession() throws Exception {
        var a = register("alice"); var b = register("bobby"); var c = register("carol");
        long conversation = request(a.wire(), "CHAT_OPEN", Protocol.object().put("userId", b.id())).path("conversationId").asLong();
        long message = request(b.wire(), "CHAT_SEND", Protocol.object().put("conversationId", conversation)
            .put("clientMessageId", "reportable").put("text", "report fixture").put("senderId", c.id())).path("messageId").asLong();
        long report = request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUserId", b.id())
            .put("messageId", message).put("reporterId", c.id())).path("reportId").asLong();
        assertEquals(a.id(), count("SELECT reporter_id FROM spam_reports WHERE report_id=" + report));
        assertEquals(b.id(), count("SELECT sender_id FROM messages WHERE message_id=" + message));
        assertEquals("alice", request(a.wire(), "AUTH_PROFILE_GET", Protocol.object().put("userId", b.id())).path("username").asText());
        assertEquals("VALIDATION", failure(() -> request(c.wire(), "REPORT_CREATE", Protocol.object()
            .put("reportedUserId", b.id()).put("messageId", message))));
        assertEquals(1, count("SELECT count(*) FROM spam_reports"));
    }

    @Test void memberAndOutsiderCannotPromoteRemoveOrReadGroupKeys() throws Exception {
        var a = register("alice"); var b = register("bobby"); var c = register("carol");
        long group = createGroup(a, "audit", "bobby");
        for (var actor : List.of(b, c)) {
            for (String type : List.of("GROUP_PROMOTE_MEMBER", "GROUP_REMOVE_MEMBER")) {
                assertEquals("FORBIDDEN", failure(() -> request(actor.wire(), type,
                    Protocol.object().put("conversationId", group).put("userId", a.id()))));
            }
        }
        for (String type : List.of("GROUP_MEMBERS", "KEY_STATE", "KEY_GET", "CHAT_HISTORY")) {
            assertEquals("FORBIDDEN", failure(() -> request(c.wire(), type,
                Protocol.object().put("conversationId", group).put("keyVersion", 1))));
        }
        assertEquals(1, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + group + " AND member_role='ADMIN'"));
        assertEquals(2, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + group + " AND left_at IS NULL"));
    }

    @Test void blockedSearchAndSqlInputsNeverExposeBlockedAccount() throws Exception {
        var a = register("alice"); var b = register("bobby");
        request(a.wire(), "BLOCK_ADD", Protocol.object().put("userId", b.id()));
        for (var actor : List.of(a, b)) {
            String target = actor == a ? "bobby" : "alice";
            var result = request(actor.wire(), "USER_SEARCH", Protocol.object().put("keyword", target).put("page", 0).put("pageSize", 20));
            assertFalse(result.toString().contains("\"username\":\"" + target + "\""), result.toString());
            var injected = request(actor.wire(), "USER_SEARCH", Protocol.object().put("keyword", "' OR 1=1 --").put("page", 0).put("pageSize", 20));
            assertFalse(injected.toString().contains("\"username\""), injected.toString());
            assertEquals("BLOCKED", failure(() -> request(actor.wire(), "FRIEND_REQUEST", Protocol.object().put("userId", actor == a ? b.id() : a.id()))));
        }
        assertEquals(0, count("SELECT count(*) FROM friend_requests"));
    }
    @Test void groupMutationRechecksSessionAfterWaitingForGroupLock() throws Exception {
        var a = register("alice"); register("bobby");
        long group = createGroup(a, "before", "bobby");
        fixture.setAutoCommit(false);
        execute("SELECT 1 FROM chat_groups WHERE conversation_id=" + group + " FOR UPDATE");
        var pending = a.wire().request("GROUP_RENAME", Protocol.object().put("conversationId", group).put("groupName", "unauthorized"), TIMEOUT);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean waiting = false;
        while (System.nanoTime() < deadline) {
            try (var observer = db.getConnection(); var q = observer.createStatement(); var rows = q.executeQuery(
                    "SELECT count(*) FROM pg_stat_activity WHERE pid<>pg_backend_pid() AND wait_event_type='Lock' AND query LIKE '%chat_groups%'")) {
                rows.next(); waiting = rows.getInt(1) > 0;
            }
            if (waiting) break;
            Thread.sleep(10);
        }
        assertTrue(waiting, "request must reach the group lock before revocation");
        execute("UPDATE user_sessions SET ended_at=clock_timestamp() WHERE user_id=" + a.id());
        fixture.commit(); fixture.setAutoCommit(true);
        assertEquals("INVALID_SESSION", failure(pending::join));
        assertEquals(1, count("SELECT count(*) FROM chat_groups WHERE conversation_id=" + group + " AND group_name='before'"));
    }

    @Test void hiddenAndClearedMessagesCannotBeUsedAsReportEvidence() throws Exception {
        var a = register("alice"); var b = register("bobby");
        long conversation = request(a.wire(), "CHAT_OPEN", Protocol.object().put("userId", b.id())).path("conversationId").asLong();
        long message = request(b.wire(), "CHAT_SEND", Protocol.object().put("conversationId", conversation)
            .put("clientMessageId", "hidden").put("text", "private")).path("messageId").asLong();
        var hide = Protocol.object().put("conversationId", conversation); hide.putArray("messageIds").add(message);
        request(a.wire(), "CHAT_HIDE", hide);
        var report = Protocol.object().put("reportedUserId", b.id()).put("messageId", message);
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", report)));
        long next = request(b.wire(), "CHAT_SEND", Protocol.object().put("conversationId", conversation)
            .put("clientMessageId", "cleared").put("text", "private")).path("messageId").asLong();
        request(a.wire(), "CHAT_CLEAR", Protocol.object().put("conversationId", conversation));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", report.deepCopy().put("messageId", next))));
        assertEquals(0, count("SELECT count(*) FROM spam_reports"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"LOCKED", "DELETED"})
    void inactiveAccountCannotUseAlreadyOpenSocket(String status) throws Exception {
        var a = register("alice"); var b = register("bobby");
        long conversation = request(a.wire(), "CHAT_OPEN", Protocol.object().put("userId", b.id())).path("conversationId").asLong();
        assertEquals("alice", request(a.wire(), "AUTH_PROFILE_GET", Protocol.object()).path("username").asText());
        execute("UPDATE users SET status='" + status + "', deleted_at=" + (status.equals("DELETED") ? "clock_timestamp()" : "NULL") + " WHERE user_id=" + a.id());
        assertThrows(CompletionException.class, () -> request(a.wire(), "CHAT_SEND", Protocol.object()
            .put("conversationId", conversation).put("clientMessageId", "inactive").put("text", "must not persist")));
        assertEquals(0, count("SELECT count(*) FROM messages"));
        assertEquals("INVALID_SESSION", failure(() -> request(uncheckedWire(), "AUTH_RESUME", Protocol.object().put("sessionToken", a.token()))));
    }

    private ChatClient uncheckedWire() {
        try { return wire(); } catch (Exception e) { throw new AssertionError(e); }
    }

    @Test void membershipAndRotationFlagRollBackTogetherOnDatabaseFailure() throws Exception {
        var a = register("alice"); var b = register("bobby");
        long group = createGroup(a, "audit", "bobby");
        execute("CREATE FUNCTION fail_rotation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test rollback' USING ERRCODE='23514'; END $$");
        execute("CREATE TRIGGER fail_rotation BEFORE UPDATE OF membership_revision ON chat_groups FOR EACH ROW EXECUTE FUNCTION fail_rotation()");
        assertEquals("DATABASE", failure(() -> request(a.wire(), "GROUP_REMOVE_MEMBER", Protocol.object().put("conversationId", group).put("userId", b.id()))));
        assertEquals(1, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + group + " AND user_id=" + b.id() + " AND left_at IS NULL"));
        assertEquals(0, count("SELECT membership_revision FROM chat_groups WHERE conversation_id=" + group));
        execute("DROP TRIGGER fail_rotation ON chat_groups");
        request(a.wire(), "GROUP_REMOVE_MEMBER", Protocol.object().put("conversationId", group).put("userId", b.id()));
        assertEquals(0, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + group + " AND user_id=" + b.id() + " AND left_at IS NULL"));
    }

    @Test void disabledLlmHasSafeErrorAndNoConversationAccess() throws Exception {
        var a = register("alice");
        assertEquals("CONFIG", failure(() -> request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", "fixture").put("conversationId", 99999))));
        assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE status='FAILED' AND error_message='IllegalStateException'"));
    }

    @Test void composerSuggestionsRejectInvalidDraftsAndContextBeforeCallingProvider() throws Exception {
        var user = register("alice");
        var validMessage = Protocol.object().put("senderId", 7).put("mine", false).put("text", "Tin nhắn");
        var valid = Protocol.object().put("input", "Bản nháp");
        valid.putArray("context").add(validMessage);

        var missingInput = valid.deepCopy();
        missingInput.remove("input");
        var missingContext = valid.deepCopy();
        missingContext.remove("context");
        var blankRequest = Protocol.object().put("input", " ");
        blankRequest.putArray("context");
        var tooManyMessages = valid.deepCopy();
        var rows = tooManyMessages.putArray("context");
        for (int index = 0; index <= LlmLimits.RECENT_MESSAGES; index++) rows.add(validMessage);
        var anonymous = wire();
        assertEquals("INVALID_SESSION", failure(() -> request(anonymous, "LLM_SUGGEST", valid)));
        for (var invalid : List.of(missingInput, missingContext, blankRequest, tooManyMessages,
                valid.deepCopy().put("input", "x".repeat(LlmLimits.INPUT_LENGTH + 1)),
                valid.deepCopy().put("input", "draft\0"))) {
            assertEquals("VALIDATION", failure(() -> request(user.wire(), "LLM_SUGGEST", invalid)));
        }

        var invalidMessages = List.of(
                validMessage.deepCopy().put("extra", true),
                validMessage.deepCopy().put("mine", "false"),
                validMessage.deepCopy().put("senderId", 7.5),
                validMessage.deepCopy().put("senderId", java.math.BigInteger.valueOf(Long.MAX_VALUE).add(java.math.BigInteger.ONE)),
                validMessage.deepCopy().put("senderId", 0),
                validMessage.deepCopy().putNull("text"),
                validMessage.deepCopy().put("text", " "),
                validMessage.deepCopy().put("text", "x".repeat(LlmLimits.INPUT_LENGTH + 1)),
                validMessage.deepCopy().put("text", "message\0")
        );
        for (var message : invalidMessages) {
            var invalid = valid.deepCopy();
            invalid.putArray("context").add(message);
            assertEquals("VALIDATION", failure(() -> request(user.wire(), "LLM_SUGGEST", invalid)));
        }
        assertEquals(0, count("SELECT count(*) FROM llm_usage_logs"));
        assertEquals("CONFIG", failure(() -> request(user.wire(), "LLM_SUGGEST", valid)));
    }

    @Test void composerSuggestionsReturnExactlyThreeOptionsAndHandleProviderFailures() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var calls = new LinkedBlockingQueue<JsonNode>();
        var options = new java.util.concurrent.atomic.AtomicReference<>("[\"Một\",\"Hai\",\"Ba\"]");
        var provider = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/", exchange -> {
            try (exchange) {
                calls.add(mapper.readTree(exchange.getRequestBody()));
                var reply = Protocol.object();
                reply.putArray("choices").addObject().putObject("message").put("content", options.get());
                byte[] body = mapper.writeValueAsBytes(reply);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        provider.start();
        try {
            server.close();
            serving.get(10, TimeUnit.SECONDS);
            llmConfig = new com.chatapp.common.config.AppConfig.Llm(true, "test",
                    "http://127.0.0.1:" + provider.getAddress().getPort(), "fixture", "fixture", 5);
            startServer();
            var user = register("alice");
            var payload = Protocol.object().put("input", " ");
            payload.putArray("context").addObject().put("senderId", user.id()).put("mine", true).put("text", "Ngữ cảnh");
            var result = request(user.wire(), "LLM_SUGGEST", payload);
            assertEquals(mapper.readTree(options.get()), result.path("options"));
            var call = calls.poll(5, TimeUnit.SECONDS);
            assertNotNull(call);
            assertEquals("system", call.at("/messages/0/role").asText());
            assertEquals("user", call.at("/messages/1/role").asText());
            var data = mapper.readTree(call.at("/messages/1/content").asText());
            assertEquals("", data.path("input").asText());
            assertEquals(1, data.path("context").size());
            assertEquals(user.id(), data.at("/context/0/senderId").asLong());
            assertTrue(data.at("/context/0/mine").asBoolean());
            assertEquals("Ngữ cảnh", data.at("/context/0/text").asText());
            assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE feature='SUGGEST_REPLY' AND status='SUCCESS'"));

            options.set("[\"Một\",\"Hai\"]");
            assertEquals("LLM_FORMAT", failure(() -> request(user.wire(), "LLM_SUGGEST", payload)));
            assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE status='FAILED' AND error_message='LLM_FORMAT'"));
        } finally {
            provider.stop(0);
        }
    }

    @Test void pendingLlmRequestDoesNotBlockTheChatSocket() throws Exception {
        var providerStarted = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        var provider = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/", exchange -> {
            try (exchange) {
                providerStarted.countDown();
                if (!releaseProvider.await(10, TimeUnit.SECONDS)) return;
                byte[] body = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        provider.start();
        try {
            server.close();
            serving.get(10, TimeUnit.SECONDS);
            llmConfig = new com.chatapp.common.config.AppConfig.Llm(true, "test",
                    "http://127.0.0.1:" + provider.getAddress().getPort(), "fixture", "fixture", 15);
            startServer();
            var user = register("alice");
            var payload = Protocol.object().put("text", "fixture");
            assertEquals("VALIDATION", failure(() -> request(user.wire(), "LLM_REWRITE", payload.deepCopy().put("mode", "other"))));
            var pending = user.wire().request("LLM_REWRITE", payload, TIMEOUT);
            assertTrue(providerStarted.await(5, TimeUnit.SECONDS));
            user.wire().request("HEARTBEAT", Protocol.object(), TIMEOUT).get(5, TimeUnit.SECONDS);
            assertFalse(pending.isDone());
            assertEquals("LLM_BUSY", failure(() -> request(user.wire(), "LLM_REWRITE", payload)));
            releaseProvider.countDown();
            assertEquals("ok", pending.get(5, TimeUnit.SECONDS).at("/result/text").textValue());
            assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE status='SUCCESS'"));
        } finally {
            releaseProvider.countDown();
            provider.stop(0);
        }
    }

    @Test void llmFailuresStoreOnlyMetadataAndNeverLogProviderContent() throws Exception {
        String marker = "PRIVATE_PROVIDER_RESPONSE_MARKER";
        var body = new java.util.concurrent.atomic.AtomicReference<>("{\"choices\":[{\"message\":{\"content\":\"ok\"}}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2}}");
        var provider = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/", exchange -> {
            byte[] bytes = body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        provider.start();
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>(); appender.start();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("com.chatapp.server"); logger.addAppender(appender);
        try {
            server.close(); serving.get(10, TimeUnit.SECONDS);
            llmConfig = new com.chatapp.common.config.AppConfig.Llm(true, "test", "http://127.0.0.1:" + provider.getAddress().getPort(), "fixture", marker, 3);
            startServer();
            var a = register("alice");
            for (String mode : List.of("REWRITE", "SUGGEST_REPLY")) {
                assertEquals("ok", request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", "fixture").put("mode", mode)).path("text").asText());
            }
            assertEquals("VALIDATION", failure(() -> request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", ""))));
            body.set("{\"" + marker + "\": invalid}");
            assertEquals("LLM_ERROR", failure(() -> request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", "fixture"))));
            assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE error_message='IOException'"));
            assertEquals(2, count("SELECT count(*) FROM llm_usage_logs WHERE status='SUCCESS' AND input_tokens=1 AND output_tokens=2"));
            assertEquals(0, count("SELECT count(*) FROM llm_usage_logs WHERE error_message LIKE '%" + marker + "%'"));
            execute("CREATE FUNCTION fail_llm_log() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'private log fixture'; END $$");
            execute("CREATE TRIGGER fail_llm_log BEFORE INSERT ON llm_usage_logs FOR EACH ROW EXECUTE FUNCTION fail_llm_log()");
            assertEquals("LLM_ERROR", failure(() -> request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", "fixture"))));
            for (var event : appender.list) {
                assertFalse(event.getFormattedMessage().contains(marker));
                assertFalse(event.getFormattedMessage().contains("private log fixture"));
            }
        } finally {
            logger.detachAppender(appender); appender.stop(); provider.stop(0);
        }
    }

    @Test void malformedGroupPayloadsHaveNoMembershipSideEffects() throws Exception {
        var a = register("alice"); var b = register("bobby");
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_CREATE", Protocol.object().put("groupName", "test").put("memberUsernames", "bobby"))));
        var create = Protocol.object().put("groupName", "test").put("encrypted", "true"); create.putArray("memberUsernames").add("bobby");
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_CREATE", create)));
        create.remove("encrypted"); create.put("groupName", " ");
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_CREATE", create)));
        long group = createGroup(a, "audit", "bobby");
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_RENAME", Protocol.object().put("conversationId", group))));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_MEMBERS", Protocol.object().put("conversationId", 0))));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "GROUP_ADD_MEMBER", Protocol.object().put("conversationId", group).put("username", "missing"))));
        assertEquals(2, count("SELECT count(*) FROM conversation_members"));
    }

    @Test void reportsValidateTargetAndBoundOptionalUserContent() throws Exception {
        var a = register("alice"); var b = register("bobby");
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUserId", a.id()))));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUserId", Long.MAX_VALUE))));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUsername", "missing"))));
        assertEquals("VALIDATION", failure(() -> request(a.wire(), "REPORT_CREATE", Protocol.object())));
        request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUsername", "bobby").put("reason", " ").put("details", "x".repeat(4100)));
        request(a.wire(), "REPORT_CREATE", Protocol.object().put("reportedUserId", b.id()).put("reason", "x".repeat(130)));
        assertEquals(1, count("SELECT count(*) FROM spam_reports WHERE reason='SPAM' AND length(details)=4000"));
        assertEquals(1, count("SELECT count(*) FROM spam_reports WHERE length(reason)=120 AND details IS NULL"));
        var dao = new com.chatapp.user.repository.SpamReportDao();
        assertTrue(dao.findActiveUserIdByUsername(fixture, " ").isEmpty());
        assertTrue(dao.findActiveUserIdByUsername(fixture, null).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> dao.create(fixture, 0, b.id(), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> dao.create(fixture, a.id(), 0, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> dao.create(fixture, Long.MAX_VALUE, b.id(), null, null, null));
    }

    @Test void invalidProviderConfigurationNeverReturnsApiKeyToUser() throws Exception {
        server.close(); serving.get(10, TimeUnit.SECONDS);
        String marker = "PRIVATE_API_KEY_MARKER";
        llmConfig = new com.chatapp.common.config.AppConfig.Llm(true, "test", "http://127.0.0.1:1", "test", marker + "\n", 3);
        startServer();
        var a = register("alice");
        var failed = assertThrows(CompletionException.class, () -> request(a.wire(), "LLM_REWRITE", Protocol.object().put("text", "fixture")));
        var error = assertInstanceOf(Protocol.Failure.class, failed.getCause());
        assertEquals("VALIDATION", error.code());
        assertFalse(error.getMessage().contains(marker));
        assertEquals(1, count("SELECT count(*) FROM llm_usage_logs WHERE error_message='IllegalArgumentException'"));
    }

}
