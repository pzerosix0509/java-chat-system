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
    private final BlockingQueue<Thread> handlers = new LinkedBlockingQueue<>();
    private Connection fixture;
    private DbUtil db;
    private ChatService chat;
    private ChatServer server;
    private CompletableFuture<Void> serving;
    private int port;
    private record User(long id, String token, ChatClient wire) { }

    @BeforeEach void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        assertNotNull(url, "CHATAPP_TEST_DB_URL is required");
        assertTrue(url.matches("jdbc:postgresql://[^/]+/core01_test(\\?.*)?"),
                "Use an isolated core01_test database");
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
        // Capture actual virtual threads, which Thread.getAllStackTraces() omits.
        router.registerPublic("QA_THREAD", (payload, peer) -> {
            handlers.add(Thread.currentThread());
            return Protocol.object();
        });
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

    @Test
    void systemAdminReadsRealGroupsAndMembershipChanges() throws Exception {
        var owner = register("owner");
        var bob = register("bob");
        var eve = register("eve");
        var adminAccount = register("systemadmin");
        execute("UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_code='ADMIN') WHERE user_id=" + adminAccount.id());
        var admin = wire();
        request(admin, "AUTH_LOGIN", Protocol.object().put("identifier", "systemadmin")
            .put("password", "ChatTest@2026").put("role", "ADMIN"));

        assertTrue(request(admin, "ADMIN_LIST_GROUPS", Protocol.object()).path("items").isEmpty());
        long group = createGroup(owner, "Zulu team", "bob");
        long other = createGroup(owner, "Alpha team", "bob");
        long duplicate = createGroup(owner, "Alpha team", "bob");
        try (var anonymous = wire()) {
            assertEquals("INVALID_SESSION", failure(() -> request(anonymous, "ADMIN_LIST_GROUPS", Protocol.object())));
        }
        var detail = Protocol.object().put("conversationId", group);
        assertEquals("FORBIDDEN", failure(() -> request(owner.wire(), "ADMIN_GET_GROUP", detail)));
        assertEquals("FORBIDDEN", failure(() -> request(eve.wire(), "ADMIN_LIST_GROUPS", Protocol.object())));
        assertEquals("VALIDATION", failure(() -> request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("direction", "INVALID"))));
        assertEquals("VALIDATION", failure(() -> request(admin, "ADMIN_GET_GROUP",
            Protocol.object().put("conversationId", "1"))));
        assertEquals("NOT_FOUND", failure(() -> request(admin, "ADMIN_GET_GROUP",
            Protocol.object().put("conversationId", Long.MAX_VALUE))));
        assertEquals(List.of(group, other, duplicate), groupIds(request(admin, "ADMIN_LIST_GROUPS", Protocol.object())));
        assertEquals(List.of(other, duplicate, group), groupIds(request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("sortBy", "NAME").put("direction", "ASC"))));
        assertEquals(List.of(group, other, duplicate), groupIds(request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("sortBy", "NAME").put("direction", "DESC"))));
        assertEquals(List.of(other, duplicate), groupIds(request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("keyword", "  ALPHA  "))));
        assertTrue(groupIds(request(admin, "ADMIN_LIST_GROUPS", Protocol.object().put("keyword", "%"))).isEmpty());
        execute("UPDATE chat_groups SET created_at=CASE WHEN conversation_id=" + group
            + " THEN '2020-01-01T00:00:00Z'::timestamptz ELSE '2021-01-01T00:00:00Z'::timestamptz END");
        assertEquals(List.of(group, other, duplicate), groupIds(request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("sortBy", "CREATED").put("direction", "ASC"))));
        assertEquals(List.of(other, duplicate, group), groupIds(request(admin, "ADMIN_LIST_GROUPS",
            Protocol.object().put("sortBy", "CREATED").put("direction", "DESC"))));

        request(owner.wire(), "GROUP_ADD_MEMBER", detail.deepCopy().put("username", "eve"));
        request(owner.wire(), "GROUP_PROMOTE_MEMBER", detail.deepCopy().put("userId", bob.id()));
        request(owner.wire(), "GROUP_RENAME", detail.deepCopy().put("groupName", "Renamed team"));
        var after = request(admin, "ADMIN_GET_GROUP", detail);
        assertEquals("Renamed team", after.at("/group/group_name").asText());
        assertEquals("owner", after.at("/group/creator_name").asText());
        assertEquals(3, after.at("/group/member_count").asInt());
        assertEquals(2, after.at("/group/admin_count").asInt());
        assertEquals(List.of("ADMIN", "ADMIN", "MEMBER"), fields(after, "member_role"));
        assertEquals(List.of("owner@example.test", "bob@example.test", "eve@example.test"), fields(after, "email"));
        assertFalse(after.path("items").get(0).has("password_hash"));
        assertEquals("FORBIDDEN", failure(() -> request(bob.wire(), "ADMIN_GET_GROUP", detail)));

        execute("UPDATE users SET status='LOCKED' WHERE user_id=" + eve.id());
        assertTrue(fields(request(admin, "ADMIN_GET_GROUP", detail), "status").contains("LOCKED"));
        request(owner.wire(), "GROUP_REMOVE_MEMBER", detail.deepCopy().put("userId", bob.id()));
        var removed = request(admin, "ADMIN_GET_GROUP", detail);
        assertEquals(2, removed.at("/group/member_count").asInt());
        assertEquals(1, removed.at("/group/admin_count").asInt());
        assertEquals(List.of("owner", "eve"), fields(removed, "username"));
        assertEquals(1, count("SELECT count(*) FROM conversation_members WHERE conversation_id=" + group
            + " AND user_id=" + bob.id() + " AND left_at IS NOT NULL"));

        // Insert a test-only set of DB rows to cross the frame-size page boundary.
        execute("INSERT INTO users(username,full_name,email,password_hash) "
            + "SELECT 'pageuser'||i,'Page user '||i,'page'||i||'@example.test','fixture' FROM generate_series(1,11) i");
        execute("INSERT INTO conversation_members(conversation_id,user_id,member_role) SELECT " + group
            + ",user_id,'MEMBER' FROM users WHERE username LIKE 'pageuser%'");
        var pageOne = request(admin, "ADMIN_GET_GROUP", detail);
        assertTrue(pageOne.path("hasNext").asBoolean());
        int pageSize = com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE;
        assertEquals(pageSize, pageOne.path("items").size());
        long cursor = pageOne.path("items").get(pageSize - 1).path("user_id").asLong();
        var pageTwo = request(admin, "ADMIN_GET_GROUP", detail.deepCopy().put("afterUserId", cursor));
        assertFalse(pageTwo.path("hasNext").asBoolean());
        assertEquals(13 - pageSize, pageTwo.path("items").size());
        assertTrue(pageTwo.path("items").get(0).path("user_id").asLong() > cursor);
    }

    @Test
    void adminActivityReadsRealClientEventsAndCountsDistinctPeersGroupsAndMonthlyUsers() throws Exception {
        execute(Files.readString(Path.of("database/sql/schema/50_reports_and_llm.sql")));
        var firstAlice = register("statsalice");
        var bob = register("statsbob");
        var carol = register("statscarol");
        var adminAccount = register("statsadmin");
        execute("UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_code='ADMIN') WHERE user_id="
            + adminAccount.id());
        var admin = wire();
        request(admin, "AUTH_LOGIN", statsLogin("statsadmin", "ADMIN"));
        String activity = "ADMIN_LIST_ACTIVE_USERS";
        String monthly = "ADMIN_GET_MONTHLY_STATISTICS";
        String dashboard = "ADMIN_GET_DASHBOARD_SUMMARY";
        for (String packet : List.of(activity, monthly, dashboard)) {
            assertEquals("FORBIDDEN", failure(() -> request(bob.wire(), packet, Protocol.object())));
        }
        try (var anonymous = wire()) {
            assertEquals("INVALID_SESSION", failure(() -> request(anonymous, dashboard, Protocol.object())));
        }
        assertEquals("VALIDATION", failure(() -> request(admin, monthly, Protocol.object().put("year", 0))));
        assertEquals("VALIDATION", failure(() -> request(admin, monthly,
            Protocol.object().put("year", 2026).put("metric", "INVALID"))));

        var compact = Protocol.object().put("keyword", "ALICE");
        assertEquals(0, request(admin, activity, compact).at("/items/0/people_chatted_with").asLong());
        var secondWire = wire();
        var secondLogin = request(secondWire, "AUTH_LOGIN", statsLogin("statsalice", "USER"));
        var alice = new User(firstAlice.id(), secondLogin.path("sessionToken").asText(), secondWire);
        long direct = request(alice.wire(), "CHAT_OPEN", Protocol.object().put("userId", bob.id()))
            .path("conversationId").asLong();
        long anotherPeer = request(alice.wire(), "CHAT_OPEN", Protocol.object().put("userId", carol.id()))
            .path("conversationId").asLong();
        long group = createGroup(alice, "Stats group", "statsbob");
        long anotherGroup = createGroup(alice, "Stats other group", "statsbob");
        send(alice, direct, "stats-1", "One");
        send(alice, direct, "stats-1", "One");
        send(alice, direct, "stats-2", "Two");
        send(alice, anotherPeer, "stats-3", "Other peer");
        send(alice, group, "stats-4", "One");
        send(alice, group, "stats-5", "Two");
        send(alice, anotherGroup, "stats-6", "Other group");
        assertEquals("FORBIDDEN", failure(() -> request(alice.wire(), activity, compact)));

        var row = request(admin, activity, compact).at("/items/0");
        assertEquals("statsalice", row.path("username").asText());
        assertEquals(2, row.path("app_open_count").asLong());
        assertEquals(2, row.path("people_chatted_with").asLong());
        assertEquals(2, row.path("groups_chatted_in").asLong());
        assertEquals(8, row.path("activity_count").asLong());
        assertEquals(0, request(admin, activity, Protocol.object().put("keyword", "statsbob"))
            .at("/items/0/people_chatted_with").asLong());
        assertEquals(1, request(admin, activity, compact.deepCopy().put("count", 8).put("comparison", "EQ"))
            .path("items").size());
        assertEquals(1, request(admin, activity, compact.deepCopy().put("count", 7).put("comparison", "GT"))
            .path("items").size());
        assertEquals(1, request(admin, activity, compact.deepCopy().put("count", 9).put("comparison", "LT"))
            .path("items").size());
        assertEquals(0, request(admin, activity, compact.deepCopy().put("count", 8).put("comparison", "LT"))
            .path("items").size());
        assertEquals("statsalice", request(admin, activity, Protocol.object().put("sortBy", "NAME")
            .put("direction", "ASC")).at("/items/0/username").asText());

        var summary = request(admin, dashboard, Protocol.object());
        assertEquals(3, summary.path("total_users").asLong());
        assertEquals(3, summary.path("active_users").asLong());
        assertEquals(2, summary.path("groups").asLong());
        assertEquals(0, summary.path("pending_reports").asLong());
        assertEquals("statsalice", summary.at("/recentUsers/0/username").asText());
        assertEquals(3, summary.path("newUsers").size());

        // Seed closed historical sessions at exact timezone boundaries without invalidating live bindings.
        insertHistoricalSession(alice, "2019-12-31T17:00:00Z", "2019-12-31T18:00:00Z");
        insertHistoricalSession(alice, "2020-01-01T16:30:00Z", "2020-01-01T18:00:00Z");
        insertHistoricalSession(bob, "2020-01-01T17:00:00Z", "2020-01-01T19:00:00Z");
        insertHistoricalSession(alice, "2020-01-31T17:00:00Z", "2020-01-31T18:00:00Z");
        insertHistoricalSession(bob, "2020-12-31T17:00:00Z", "2020-12-31T18:00:00Z");
        var day = Protocol.object().put("from", "2020-01-02").put("to", "2020-01-02");
        assertTrue(request(admin, activity, day.deepCopy().put("keyword", "statsalice")).path("items").isEmpty());
        assertEquals("statsbob", request(admin, activity, day).at("/items/0/username").asText());
        execute("UPDATE users SET created_at='2019-12-31T17:00:00Z' WHERE user_id=" + alice.id());
        execute("UPDATE users SET created_at='2019-12-31T16:59:59.999999Z' WHERE user_id=" + bob.id());
        execute("UPDATE users SET created_at='2020-12-31T16:59:59.999999Z' WHERE user_id=" + carol.id());
        var years = Protocol.object().put("year", 2020);
        var registrations = request(admin, monthly, years.deepCopy().put("metric", "REGISTRATION")).path("items");
        assertEquals(12, registrations.size());
        assertEquals(1, registrations.at("/0/count").asLong());
        assertEquals(1, registrations.at("/11/count").asLong());
        assertEquals(0, registrations.at("/2/count").asLong());
        var active = request(admin, monthly, years.deepCopy().put("metric", "ACTIVITY")).path("items");
        assertEquals(12, active.size());
        assertEquals(2, active.at("/0/count").asLong());
        assertEquals(1, active.at("/1/count").asLong());
        assertEquals(0, active.at("/11/count").asLong());
        for (String metric : List.of("REGISTRATION", "ACTIVITY")) {
            var empty = request(admin, monthly, Protocol.object().put("year", 1990).put("metric", metric)).path("items");
            assertEquals(12, empty.size());
            for (int month = 1; month <= 12; month++) {
                assertEquals(month, empty.get(month - 1).path("month").asInt());
                assertEquals(0, empty.get(month - 1).path("count").asLong());
            }
        }
    }

    private static ObjectNode statsLogin(String name, String role) {
        return Protocol.object().put("identifier", name).put("password", "ChatTest@2026").put("role", role);
    }

    private void insertHistoricalSession(User user, String start, String end) throws SQLException {
        try (var statement = fixture.prepareStatement("""
            INSERT INTO user_sessions (user_id, session_id, started_at, last_seen_at, ended_at)
            VALUES (?, ?, ?::timestamptz, ?::timestamptz, ?::timestamptz)
            """)) {
            statement.setLong(1, user.id());
            statement.setObject(2, UUID.randomUUID());
            statement.setString(3, start);
            statement.setString(4, end);
            statement.setString(5, end);
            statement.executeUpdate();
        }
    }

    private static List<Long> groupIds(JsonNode response) {
        List<Long> ids = new ArrayList<>();
        response.path("items").forEach(row -> ids.add(row.path("conversation_id").asLong()));
        return ids;
    }

    private static List<String> fields(JsonNode response, String field) {
        List<String> values = new ArrayList<>();
        response.path("items").forEach(row -> values.add(row.path(field).asText()));
        return values;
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
    void globalMessageSearchIncludesGroupsAcrossPagesAndRespectsMembership() throws Exception {
        var owner = register("owner");
        var member = register("member");
        var outsider = register("outsider");
        long group = createGroup(owner, "Study", "member");
        long direct = request(member.wire(), "CHAT_OPEN", Protocol.object().put("userId", owner.id()))
                .path("conversationId").asLong();
        long older = request(owner.wire(), "CHAT_SEND", Protocol.object().put("conversationId", group)
                .put("clientMessageId", "group-search").put("text", "Group NEEDLE")).path("messageId").asLong();
        long newer = request(owner.wire(), "CHAT_SEND", Protocol.object().put("conversationId", direct)
                .put("clientMessageId", "direct-search").put("text", "Direct needle")).path("messageId").asLong();

        var query = Protocol.object().put("term", "needle").put("limit", 1);
        var first = request(member.wire(), "CHAT_SEARCH", query);
        assertEquals(newer, first.at("/messages/0/messageId").asLong());
        query.put("beforeMessageId", first.path("nextCursor").asLong());
        var second = request(member.wire(), "CHAT_SEARCH", query);
        assertEquals(older, second.at("/messages/0/messageId").asLong());
        assertEquals(group, second.at("/messages/0/conversationId").asLong());
        assertTrue(request(outsider.wire(), "CHAT_SEARCH", query).path("messages").isEmpty());

        request(member.wire(), "GROUP_LEAVE", Protocol.object().put("conversationId", group));
        assertTrue(request(member.wire(), "CHAT_SEARCH", query).path("messages").isEmpty());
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
        assertEquals("owner", ack.path("senderUsername").asText());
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
        var previous = send(bob, groupId, "before-departure", "hello before leaving");
        assertEquals(previous, ownerEvents.poll(5, TimeUnit.SECONDS));
        assertEquals(previous, danaEvents.poll(5, TimeUnit.SECONDS));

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
        var history = request(owner.wire(), "CHAT_HISTORY", scope).path("messages");
        assertEquals(previous.path("messageId"), history.path(0).path("messageId"));
        assertEquals("bob", history.path(0).path("senderUsername").asText());

        var ownerMessages = new LinkedBlockingQueue<JsonNode>();
        owner.wire().onEvent(event -> {
            if ("CHAT_MESSAGE".equals(event.path("event").asText())) ownerMessages.add(event.path("payload"));
        });
        var ack = send(eve, groupId, "eve-ok", "still here");
        assertEquals(ack, ownerMessages.poll(5, TimeUnit.SECONDS));
        assertNull(bobEvents.poll(300, TimeUnit.MILLISECONDS));
        assertNull(danaEvents.poll(300, TimeUnit.MILLISECONDS));
        assertEquals(2, count("SELECT count(*) FROM messages WHERE conversation_id=" + groupId));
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

    @Test
    @Timeout(90)
    void threeClientsSendDirectAndGroupBatchesWithoutLosingCommittedIds() throws Exception {
        var users = List.of(register("alice"), register("bravo"), register("carol"));
        long group = createGroup(users.getFirst(), "QA", "bravo", "carol");
        var direct = new ArrayList<Long>();
        var inboxes = new ArrayList<BlockingQueue<JsonNode>>();
        for (int i = 0; i < users.size(); i++) {
            var user = users.get(i);
            var peer = users.get((i + 1) % users.size());
            direct.add(request(user.wire(), "CHAT_OPEN", Protocol.object().put("userId", peer.id()))
                    .required("conversationId").asLong());
            var inbox = new LinkedBlockingQueue<JsonNode>();
            inboxes.add(inbox);
            user.wire().onEvent(event -> {
                if ("CHAT_MESSAGE".equals(event.path("event").asText())) inbox.add(event.required("payload"));
            });
        }

        int rounds = 20;
        int total = rounds * users.size() * 2;
        assertEquals(0, count("SELECT count(*) FROM messages"));
        var barrier = new CyclicBarrier(users.size());
        var acks = new ConcurrentHashMap<Long, JsonNode>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<Void>>();
            for (int i = 0; i < users.size(); i++) {
                var user = users.get(i);
                long conversation = direct.get(i);
                jobs.add(pool.submit(() -> {
                    long last = 0;
                    for (int n = 0; n < rounds; n++) {
                        barrier.await(15, TimeUnit.SECONDS);
                        for (long target : new long[]{conversation, group}) {
                            String key = user.id() + "-" + target + "-" + n;
                            var ack = send(user, target, key, key);
                            long id = ack.required("messageId").asLong();
                            assertEquals(user.id(), ack.required("senderId").asLong());
                            assertEquals(target, ack.required("conversationId").asLong());
                            assertEquals(key, ack.required("clientMessageId").asText());
                            assertEquals(key, ack.required("text").asText());
                            assertTrue(id > last, "Sequential sends must advance the cursor");
                            assertNull(acks.putIfAbsent(id, ack));
                            last = id;
                        }
                    }
                    return null;
                }));
            }
            for (var job : jobs) job.get(60, TimeUnit.SECONDS);
        }
        assertEquals(total, acks.size());
        for (int i = 0; i < users.size(); i++) {
            var user = users.get(i);
            long incoming = direct.get((i + users.size() - 1) % users.size());
            var expected = new HashMap<Long, JsonNode>();
            acks.forEach((id, ack) -> {
                long target = ack.required("conversationId").asLong();
                if (target == incoming || (target == group && ack.required("senderId").asLong() != user.id()))
                    expected.put(id, ack);
            });
            var inbox = inboxes.get(i);
            while (!expected.isEmpty()) {
                var event = inbox.poll(10, TimeUnit.SECONDS);
                assertNotNull(event, () -> "Missing IDs " + expected.keySet());
                assertEquals(expected.remove(event.required("messageId").asLong()), event);
            }
            assertNull(inbox.poll(200, TimeUnit.MILLISECONDS));
            var history = request(user.wire(), "CHAT_HISTORY", Protocol.object()
                    .put("conversationId", group).put("limit", 100)).required("messages");
            var groupIds = acks.keySet().stream()
                    .filter(id -> acks.get(id).required("conversationId").asLong() == group).sorted().toList();
            assertEquals(groupIds.size(), history.size());
            for (int j = 0; j < groupIds.size(); j++)
                assertEquals(groupIds.get(j), history.get(j).required("messageId").asLong());
        }
        // Replaying a request must return the original ACK and leave the persisted set unchanged.
        for (var user : users) {
            String key = user.id() + "-" + group + "-0";
            var retry = send(user, group, key, key);
            assertEquals(key, retry.required("clientMessageId").asText());
            assertEquals(acks.get(retry.required("messageId").asLong()), retry);
        }
        var remaining = new HashMap<>(acks);
        try (var q = fixture.createStatement(); var rows = q.executeQuery(
                "SELECT message_id, conversation_id, sender_id, client_message_id, body_text FROM messages")) {
            while (rows.next()) {
                var ack = remaining.remove(rows.getLong(1));
                assertNotNull(ack);
                assertEquals(ack.required("conversationId").asLong(), rows.getLong(2));
                assertEquals(ack.required("senderId").asLong(), rows.getLong(3));
                assertEquals(ack.required("clientMessageId").asText(), rows.getString(4));
                assertEquals(ack.required("text").asText(), rows.getString(5));
            }
        }
        assertTrue(remaining.isEmpty(), () -> "Lost ACKs " + remaining.keySet());
        System.out.printf("QA-01 clients=3 rows=0->%d retries=3 ids=%s%n", total, new TreeSet<>(acks.keySet()));
    }

    @Test
    @Timeout(60)
    void repeatedLogoutResumeAndTruncatedRequestsReleaseHandlers() throws Exception {
        var user = register("alice");
        for (int i = 0; i < 8; i++) {
            try (var client = user.wire()) {
                request(client, "QA_THREAD", Protocol.object());
                request(client, "AUTH_LOGOUT", Protocol.object().put("sessionToken", user.token()));
            }
            awaitHandlerExit();
            assertEquals(0, count("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                var out = socket.getOutputStream();
                Protocol.write(out, Protocol.request("QA_THREAD", "probe", Protocol.object()));
                assertTrue(Protocol.read(socket.getInputStream()).required("ok").asBoolean());
                out.write("{\"version\":1,\"type\":\"AUTH_LOGIN\"".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            awaitHandlerExit();
            if (i == 7) break;
            String token;
            try (var next = wire()) {
                token = request(next, "AUTH_LOGIN", Protocol.object().put("identifier", "alice")
                        .put("password", "ChatTest@2026").put("role", "USER")).required("sessionToken").asText();
                request(next, "QA_THREAD", Protocol.object());
            }
            awaitHandlerExit();
            var resumed = wire();
            request(resumed, "AUTH_RESUME", Protocol.object().put("sessionToken", token));
            assertEquals(1, count("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
            user = new User(user.id(), token, resumed);
        }
        System.out.println("QA-01 logout=8 resume=7 truncated=8 handlers joined=23 open sessions=0");
    }

    private void awaitHandlerExit() throws InterruptedException {
        var handler = handlers.poll(5, TimeUnit.SECONDS);
        assertNotNull(handler);
        assertTrue(handler.join(Duration.ofSeconds(5)), () -> "Handler still alive: " + handler);
    }

}
