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
class GroupChatIT {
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

    @Test
    void createGroupRequiresAnotherMemberAndPersistsMembership() throws Exception {
        var owner = register("owner");
        register("bob");

        assertEquals("VALIDATION", failure(() -> createGroup(owner, "Solo")));

        long groupId = createGroup(owner, "Study", "bob");
        assertTrue(groupId > 0);

        var listed = request(owner.wire(), "GROUP_LIST", Protocol.object()).path("groups");
        assertEquals(1, listed.size());
        assertEquals("Study", listed.get(0).path("groupName").asText());
        assertEquals("ADMIN", listed.get(0).path("role").asText());
        assertEquals(2, listed.get(0).path("memberCount").asInt());
        assertEquals(2, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + groupId + " AND left_at IS NULL"));
    }

    @Test
    void onlyAdminCanManageMembersAndChangesArePersisted() throws Exception {
        var owner = register("owner");
        var bob = register("bob");
        var eve = register("eve");
        var mallory = register("mallory");
        long groupId = createGroup(owner, "Study", "bob");

        assertEquals("FORBIDDEN", failure(() -> request(bob.wire(), "GROUP_ADD_MEMBER",
                Protocol.object().put("conversationId", groupId).put("username", "eve"))));

        request(owner.wire(), "GROUP_ADD_MEMBER", Protocol.object().put("conversationId", groupId).put("username", "eve"));
        request(owner.wire(), "GROUP_PROMOTE_MEMBER", Protocol.object().put("conversationId", groupId).put("userId", bob.id()));
        request(owner.wire(), "GROUP_RENAME", Protocol.object().put("conversationId", groupId).put("groupName", "Study 2"));

        assertEquals("FORBIDDEN", failure(() -> request(eve.wire(), "GROUP_REMOVE_MEMBER",
                Protocol.object().put("conversationId", groupId).put("userId", bob.id()))));
        assertEquals("FORBIDDEN", failure(() -> request(mallory.wire(), "GROUP_MEMBERS",
                Protocol.object().put("conversationId", groupId))));

        var groups = request(eve.wire(), "GROUP_LIST", Protocol.object()).path("groups");
        assertEquals("Study 2", groups.get(0).path("groupName").asText());
        var members = request(owner.wire(), "GROUP_MEMBERS", Protocol.object().put("conversationId", groupId)).path("members");
        assertEquals(3, members.size());
        assertEquals("ADMIN", members.get(0).path("role").asText().equals("ADMIN") || members.get(1).path("role").asText().equals("ADMIN") || members.get(2).path("role").asText().equals("ADMIN") ? "ADMIN" : "NO");
        // bob promoted
        boolean bobAdmin = false;
        for (JsonNode member : members) if (member.path("userId").asLong() == bob.id()) bobAdmin = "ADMIN".equals(member.path("role").asText());
        assertTrue(bobAdmin);
    }

    @Test
    void groupChatFansOutToMembersAndOfflineMemberSyncsHistory() throws Exception {
        var owner = register("owner");
        var bob = register("bob");
        var eve = register("eve");
        long groupId = createGroup(owner, "Study", "bob", "eve");

        var bobEvents = new LinkedBlockingQueue<JsonNode>();
        var eveEvents = new LinkedBlockingQueue<JsonNode>();
        bob.wire().onEvent(event -> { if ("CHAT_MESSAGE".equals(event.path("event").asText())) bobEvents.add(event.path("payload")); });
        eve.wire().onEvent(event -> { if ("CHAT_MESSAGE".equals(event.path("event").asText())) eveEvents.add(event.path("payload")); });

        var ack = send(owner, groupId, "g1", "hello group");
        assertEquals(owner.id(), ack.path("senderId").asLong());
        assertEquals(groupId, ack.path("conversationId").asLong());
        assertEquals("g1", ack.path("clientMessageId").asText());
        assertEquals(ack, bobEvents.poll(5, TimeUnit.SECONDS));
        assertEquals(ack, eveEvents.poll(5, TimeUnit.SECONDS));
        assertEquals(1, count("SELECT count(*) FROM messages WHERE conversation_id=" + groupId));

        // offline member receives via history/sync
        eve.wire().close();
        var ack2 = send(owner, groupId, "g2", "offline message");
        assertTrue(ack2.path("messageId").asLong() > 0);
        var eveBackWire = wire();
        request(eveBackWire, "AUTH_LOGIN", Protocol.object().put("identifier", "eve").put("password", "ChatTest@2026").put("role", "USER"));
        var history = request(eveBackWire, "CHAT_HISTORY", Protocol.object().put("conversationId", groupId).put("limit", 100)).path("messages");
        assertEquals(2, history.size());
        assertEquals("hello group", history.get(0).path("text").asText());
        assertEquals("offline message", history.get(1).path("text").asText());

        // idempotency
        assertEquals(ack, send(owner, groupId, "g1", "hello group"));
        assertEquals("IDEMPOTENCY_CONFLICT", failure(() -> send(owner, groupId, "g1", "changed")));
        assertEquals(2, count("SELECT count(*) FROM messages WHERE conversation_id=" + groupId));
    }

    @Test
    void departedMembersReceiveTheirGroupChangeAndLoseChatAccess() throws Exception {
        var owner = register("owner");
        var bob = register("bob");
        var eve = register("eve");
        var dana = register("dana");
        long groupId = createGroup(owner, "Study", "bob", "eve", "dana");
        var ownerEvents = groupEvents(owner);
        var bobEvents = groupEvents(bob);
        var danaEvents = groupEvents(dana);
        var scope = Protocol.object().put("conversationId", groupId);

        request(owner.wire(), "GROUP_REMOVE_MEMBER", scope.deepCopy().put("userId", bob.id()));
        assertGroupChange(bobEvents, groupId, "REMOVE", bob.id());
        assertGroupChange(ownerEvents, groupId, "REMOVE", bob.id());
        assertGroupChange(danaEvents, groupId, "REMOVE", bob.id());

        request(dana.wire(), "GROUP_LEAVE", scope);
        assertGroupChange(danaEvents, groupId, "LEFT", dana.id());
        assertGroupChange(ownerEvents, groupId, "LEFT", dana.id());
        assertEquals(2, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + groupId + " AND left_at IS NULL"));
        for (var former : List.of(bob, dana)) {
            assertTrue(request(former.wire(), "GROUP_LIST", Protocol.object()).path("groups").isEmpty());
            assertEquals("FORBIDDEN", failure(() -> send(former, groupId, "after-departure", "hi")));
            assertEquals("FORBIDDEN", failure(() -> request(former.wire(), "CHAT_HISTORY", scope)));
        }

        var ownerMessages = new LinkedBlockingQueue<JsonNode>();
        owner.wire().onEvent(event -> {
            if ("CHAT_MESSAGE".equals(event.path("event").asText())) ownerMessages.add(event.path("payload"));
        });
        var ack = send(eve, groupId, "eve-ok", "still here");
        assertEquals(ack, ownerMessages.poll(5, TimeUnit.SECONDS));
        assertNull(bobEvents.poll(300, TimeUnit.MILLISECONDS));
        assertNull(danaEvents.poll(300, TimeUnit.MILLISECONDS));
        assertEquals(1, count("SELECT count(*) FROM messages WHERE conversation_id=" + groupId));
    }

    private void assertGroupChange(LinkedBlockingQueue<JsonNode> events, long groupId, String type, long userId)
            throws InterruptedException {
        var event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event, "Missing " + type + " group event");
        assertEquals(groupId, event.path("conversationId").asLong());
        assertEquals(type, event.path("change").asText());
        assertEquals(userId, event.path("userId").asLong());
    }

    private LinkedBlockingQueue<JsonNode> groupEvents(User user) {
        var events = new LinkedBlockingQueue<JsonNode>();
        user.wire().onEvent(event -> {
            var payload = event.path("payload");
            if ("CHAT_MESSAGE".equals(event.path("event").asText())
                    || ("GROUP_CHANGED".equals(event.path("event").asText())
                        && !"CREATED".equals(payload.path("change").asText()))) {
                events.add(payload);
            }
        });
        return events;
    }
}
