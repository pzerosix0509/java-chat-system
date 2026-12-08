package com.chatapp.server;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FriendshipIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final String schema = "social_" + UUID.randomUUID().toString().replace("-", "");
    private final List<ChatClient> clients = new ArrayList<>();
    private Connection fixture;
    private DbUtil database;
    private ChatServer server;
    private CompletableFuture<Void> serving;
    private int port;

    private record User(long id, String name, ChatClient wire, LinkedBlockingQueue<JsonNode> changes) { }

    @BeforeEach
    void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        String username = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String password = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        fixture = DriverManager.getConnection(url, username, password);
        execute("CREATE SCHEMA " + schema);
        fixture.setSchema(schema);
        for (String file : List.of("00_database.sql", "10_users_auth.sql", "20_social.sql",
                "30_conversations.sql", "40_messages.sql")) {
            execute(Files.readString(Path.of("database/sql/schema", file)));
        }
        database = new DbUtil(new DatabaseConfig(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                username, password, "org.postgresql.Driver", 8));
        var router = new MessageRouter();
        var auth = new AccountAuthService(database, new PasswordHasher("argon2id"));
        var sessions = auth.registerHandlers(router, Duration.ofMinutes(5), Clock.systemUTC());
        new FriendshipHandler(auth, new FriendshipService(database), sessions).registerHandlers(router);
        new BlockHandler(auth, new BlockService(database), sessions).registerHandlers(router);
        new SearchHandler(auth, new SearchService(database)).registerHandlers(router);
        new DirectMessageHandler(new ChatService(database), sessions).registerHandlers(router);
        var listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        port = listener.getLocalPort();
        server = new ChatServer(listener, router);
        serving = CompletableFuture.runAsync(() -> {
            try { server.serve(); } catch (Exception failure) { throw new CompletionException(failure); }
        });
    }

    @AfterEach
    void stop() throws Exception {
        clients.forEach(ChatClient::close);
        if (server != null) server.close();
        if (serving != null) serving.get(10, TimeUnit.SECONDS);
        if (database != null) database.close();
        if (fixture != null) {
            try (var connection = fixture) { execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE"); }
        }
    }

    @Test
    void rejectAcceptRemoveAndRefreshOnlyTheInvolvedClients() throws Exception {
        User a = register("sender"), b = register("receiver"), unrelated = register("unrelated");
        assertCode("VALIDATION", a, "FRIEND_REQUEST", userId(a.id()));
        assertCode("NOT_FOUND", a, "FRIEND_REQUEST", userId(Long.MAX_VALUE));
        try (var guest = new ChatClient("127.0.0.1", port, TIMEOUT)) {
            var failure = assertThrows(CompletionException.class,
                    () -> guest.request("FRIEND_REQUESTS_LIST", Protocol.object(), TIMEOUT).join());
            assertEquals("INVALID_SESSION", assertInstanceOf(Protocol.Failure.class, failure.getCause()).code());
        }

        long rejected = sendRequest(a, b);
        assertChanges(a, b);
        assertEquals("OUTGOING", relationship(a, b));
        assertEquals("INCOMING", relationship(b, a));
        assertTrue(incoming(a).isEmpty());
        assertTrue(incoming(unrelated).isEmpty());
        assertEquals(rejected, incoming(b).get(0).path("requestId").asLong());
        assertCode("REQUEST_PENDING", a, "FRIEND_REQUEST", userId(b.id()));
        assertCode("REQUEST_PENDING", b, "FRIEND_REQUEST", userId(a.id()));
        assertCode("NOT_FOUND", a, "FRIEND_ACCEPT", requestId(rejected).put("receiverId", b.id()));
        assertCode("NOT_FOUND", unrelated, "FRIEND_REJECT", requestId(rejected));
        assertEquals("PENDING", status(rejected));
        assertEquals(0, count("SELECT count(*) FROM friendships"));

        request(b, "FRIEND_REJECT", requestId(rejected));
        assertChanges(a, b);
        assertEquals("REJECTED", status(rejected));
        assertTrue(incoming(b).isEmpty());
        assertEquals("NONE", relationship(a, b));
        assertCode("REQUEST_RESOLVED", b, "FRIEND_ACCEPT", requestId(rejected));

        // Send from the higher ID to prove accept stores the canonical pair.
        long accepted = sendRequest(b, a);
        assertChanges(a, b);
        request(a, "FRIEND_ACCEPT", requestId(accepted));
        assertChanges(a, b);
        assertEquals("ACCEPTED", status(accepted));
        assertEquals(1, count("SELECT count(*) FROM friendships WHERE user_low_id=" + a.id()
                + " AND user_high_id=" + b.id()));
        assertEquals("FRIEND", relationship(a, b));
        assertEquals("FRIEND", relationship(b, a));
        assertEquals(b.id(), request(a, "FRIENDS_LIST", Protocol.object()).at("/friends/0/userId").asLong());
        assertEquals(a.id(), request(b, "FRIENDS_LIST", Protocol.object()).at("/friends/0/userId").asLong());
        assertCode("ALREADY_FRIENDS", a, "FRIEND_REQUEST", userId(b.id()));

        request(a, "FRIEND_REMOVE", userId(b.id()));
        assertChanges(a, b);
        assertEquals("NONE", relationship(b, a));
        assertTrue(request(b, "FRIENDS_LIST", Protocol.object()).path("friends").isEmpty());
        assertCode("NOT_FRIENDS", a, "FRIEND_REMOVE", userId(b.id()));
        assertEquals("ACCEPTED", status(accepted));
        assertNull(unrelated.changes().poll(250, TimeUnit.MILLISECONDS));
    }

    @Test
    void failedAcceptRestoresPendingAndSuccessfulRetryCreatesFriendship() throws Exception {
        User a = register("sender"), b = register("receiver");
        long pending = sendRequest(a, b);
        assertChanges(a, b);
        execute("ALTER TABLE friendships ADD CONSTRAINT fail_friendship CHECK (user_low_id <> " + a.id() + ")");
        assertCode("DATABASE", b, "FRIEND_ACCEPT", requestId(pending));
        assertEquals("PENDING", status(pending));
        assertEquals(1, count("SELECT count(*) FROM friend_requests WHERE responded_at IS NULL"));
        assertEquals(pending, incoming(b).get(0).path("requestId").asLong());
        assertEquals(0, count("SELECT count(*) FROM friendships"));
        assertNull(a.changes().poll(250, TimeUnit.MILLISECONDS));
        execute("ALTER TABLE friendships DROP CONSTRAINT fail_friendship");

        request(b, "FRIEND_ACCEPT", requestId(pending));
        assertChanges(a, b);
        assertEquals("ACCEPTED", status(pending));
        assertEquals(1, count("SELECT count(*) FROM friendships"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void blockRollbackRestoresExistingRowsThenBlockPreventsRequestsAndChat(boolean blockerSentPending) throws Exception {
        User a = register("sender"), b = register("receiver");
        long accepted = sendRequest(a, b);
        request(b, "FRIEND_ACCEPT", requestId(accepted));
        assertChanges(a, b);
        assertChanges(a, b);
        long conversationId = request(a, "CHAT_OPEN", userId(b.id())).path("conversationId").asLong();
        // Legacy data can have a pending request alongside a friendship.
        long sender = blockerSentPending ? a.id() : b.id();
        long receiver = blockerSentPending ? b.id() : a.id();
        execute("INSERT INTO friend_requests (sender_id, receiver_id) VALUES (" + sender + "," + receiver + ")");
        execute("ALTER TABLE friend_requests ADD CONSTRAINT fail_cancel CHECK (status <> 'CANCELLED')");
        assertCode("VALIDATION", a, "BLOCK_ADD", userId(a.id()));
        assertCode("DATABASE", a, "BLOCK_ADD", userId(b.id()));
        assertEquals(0, count("SELECT count(*) FROM user_blocks"));
        assertEquals(1, count("SELECT count(*) FROM friendships"));
        assertEquals(1, count("SELECT count(*) FROM friend_requests WHERE status='PENDING'"));
        assertNull(b.changes().poll(250, TimeUnit.MILLISECONDS));
        assertEquals(conversationId, request(a, "CHAT_OPEN", userId(b.id())).path("conversationId").asLong());
        execute("ALTER TABLE friend_requests DROP CONSTRAINT fail_cancel");

        request(a, "BLOCK_ADD", userId(b.id()));
        assertChanges(a, b);
        assertEquals(0, count("SELECT count(*) FROM friendships"));
        assertEquals(0, count("SELECT count(*) FROM friend_requests WHERE status='PENDING'"));
        assertEquals(1, count("SELECT count(*) FROM friend_requests WHERE status='CANCELLED' AND responded_at IS NOT NULL"));
        assertTrue(incoming(a).isEmpty());
        assertTrue(incoming(b).isEmpty());
        assertTrue(search(a, b).isEmpty());
        assertTrue(search(b, a).isEmpty());
        assertCode("BLOCKED", a, "FRIEND_REQUEST", userId(b.id()));
        assertCode("BLOCKED", b, "FRIEND_REQUEST", userId(a.id()));
        assertCode("BLOCKED", b, "CHAT_OPEN", userId(a.id()));
        assertCode("BLOCKED", a, "CHAT_SEND", Protocol.object().put("conversationId", conversationId)
                .put("clientMessageId", "blocked-social").put("text", "blocked"));
        assertCode("BLOCKED", b, "CHAT_HISTORY", Protocol.object().put("conversationId", conversationId));

        request(a, "BLOCK_REMOVE", userId(b.id()));
        assertChanges(a, b);
        assertEquals("NONE", relationship(b, a));
        assertTrue(sendRequest(b, a) > 0);
    }

    @Test
    void concurrentCrossRequestsAcceptsAndBlockPreserveOneRelationship() throws Exception {
        User a = register("first"), b = register("second");
        var service = new FriendshipService(database);
        var requestGate = new CountDownLatch(1);
        var left = concurrent(requestGate, () -> service.request(a.id(), b.id()));
        var right = concurrent(requestGate, () -> service.request(b.id(), a.id()));
        requestGate.countDown();
        String first = left.get(10, TimeUnit.SECONDS);
        String second = right.get(10, TimeUnit.SECONDS);
        assertTrue(first.equals("REQUEST_PENDING") ^ second.equals("REQUEST_PENDING"));
        boolean leftWon = !first.equals("REQUEST_PENDING");
        long pending = Long.parseLong(leftWon ? first : second);
        User receiver = leftWon ? b : a;
        assertEquals(1, count("SELECT count(*) FROM friend_requests WHERE status='PENDING'"));

        var acceptGate = new CountDownLatch(1);
        var firstAccept = concurrent(acceptGate, () -> service.respond(receiver.id(), pending, true));
        var secondAccept = concurrent(acceptGate, () -> service.respond(receiver.id(), pending, true));
        acceptGate.countDown();
        String one = firstAccept.get(10, TimeUnit.SECONDS);
        String two = secondAccept.get(10, TimeUnit.SECONDS);
        assertEquals(java.util.Set.of(Long.toString(leftWon ? a.id() : b.id()), "REQUEST_RESOLVED"),
                java.util.Set.of(one, two));
        assertEquals(1, count("SELECT count(*) FROM friendships"));
        assertEquals("ACCEPTED", status(pending));

        request(a, "FRIEND_REMOVE", userId(b.id()));
        long next = sendRequest(a, b);
        var accept = b.wire().request("FRIEND_ACCEPT", requestId(next), TIMEOUT);
        var block = a.wire().request("BLOCK_ADD", userId(b.id()), TIMEOUT);
        block.get(10, TimeUnit.SECONDS);
        try {
            accept.join();
            assertEquals("ACCEPTED", status(next));
        } catch (CompletionException failure) {
            assertEquals("BLOCKED", assertInstanceOf(Protocol.Failure.class, failure.getCause()).code());
            assertEquals("CANCELLED", status(next));
        }
        assertEquals(0, count("SELECT count(*) FROM friendships"));
        assertEquals(0, count("SELECT count(*) FROM friend_requests WHERE status='PENDING'"));
        assertEquals(1, count("SELECT count(*) FROM user_blocks"));
    }

    private CompletableFuture<String> concurrent(CountDownLatch start, SqlAction action) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError("start gate timed out");
                return Long.toString(action.run());
            } catch (FriendshipService.Rejected rejected) {
                return rejected.code;
            } catch (Exception failure) {
                throw new CompletionException(failure);
            }
        }, command -> Thread.startVirtualThread(command));
    }

    @FunctionalInterface
    private interface SqlAction { long run() throws SQLException; }

    @Test
    void adminStatisticsReadRealGraphAndVietnamRegistrationDays() throws Exception {
        execute(Files.readString(Path.of("database/sql/schema/60_views.sql")));
        User a = register("stats_a"), b = register("stats_b"), c = register("stats_c"),
            d = register("stats_d"), e = register("stats_e"), f = register("stats_f");
        var viewer = register("stats_admin");
        execute("UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_code='ADMIN') WHERE user_id=" + viewer.id());
        var socket = new ChatClient("127.0.0.1", port, TIMEOUT);
        clients.add(socket);
        var admin = new User(viewer.id(), viewer.name(), socket, new LinkedBlockingQueue<>());
        request(admin, "AUTH_LOGIN", Protocol.object().put("identifier", viewer.name())
            .put("password", "SocialTest@2026").put("role", "ADMIN"));
        String registrations = "ADMIN_LIST_NEW_USERS", friends = "ADMIN_LIST_FRIEND_COUNTS";
        assertCode("FORBIDDEN", a, registrations, Protocol.object());
        assertCode("FORBIDDEN", a, friends, Protocol.object());
        try (var anonymous = new ChatClient("127.0.0.1", port, TIMEOUT)) {
            var failure = assertThrows(CompletionException.class,
                () -> anonymous.request(friends, Protocol.object(), TIMEOUT).join());
            assertEquals("INVALID_SESSION", assertInstanceOf(Protocol.Failure.class, failure.getCause()).code());
        }
        assertCode("VALIDATION", admin, registrations, Protocol.object().put("from", "2026-12-10").put("to", "2026-12-08"));
        assertCode("VALIDATION", admin, friends, Protocol.object().put("count", -1).put("comparison", "GT"));
        assertCode("VALIDATION", admin, friends, Protocol.object().put("comparison", "EQ"));

        setRegistration(a, "2026-12-07T16:59:59.999999Z");
        setRegistration(b, "2026-12-07T17:00:00Z");
        setRegistration(c, "2026-12-09T16:59:59.999999Z");
        setRegistration(d, "2026-12-09T17:00:00Z");
        setRegistration(e, "2026-12-07T17:00:00Z");
        setRegistration(f, "2026-12-01T00:00:00Z");
        execute("UPDATE users SET status='DELETED', deleted_at=clock_timestamp() WHERE user_id=" + e.id());
        execute("UPDATE users SET status='LOCKED' WHERE user_id=" + c.id());
        var dates = Protocol.object().put("from", "2026-12-08").put("to", "2026-12-09");
        assertEquals(List.of(c.name(), b.name()), names(request(admin, registrations, dates)));
        assertEquals(List.of(b.name(), c.name()), names(request(admin, registrations, dates.deepCopy()
            .put("sortBy", "NAME").put("direction", "ASC"))));
        assertEquals(List.of(b.name()), names(request(admin, registrations, dates.deepCopy().put("keyword", " STATS_B "))));
        assertTrue(names(request(admin, registrations, dates.deepCopy().put("keyword", "no-match"))).isEmpty());
        execute("UPDATE users SET status='ACTIVE', deleted_at=NULL WHERE user_id IN (" + c.id() + "," + e.id() + ")");

        // A-B-C makes a cycle. Both B and C lead to D.
        for (List<User> edge : List.of(List.of(a,b), List.of(a,c), List.of(b,c), List.of(b,d), List.of(c,d), List.of(d,e))) {
            execute("INSERT INTO friendships(user_low_id,user_high_id) VALUES (" + edge.get(0).id() + "," + edge.get(1).id() + ")");
        }
        sendRequest(a, f);
        assertCounts(admin, a.name(), 2, 1, 3);
        assertCounts(admin, b.name(), 3, 1, 4);
        assertCounts(admin, e.name(), 1, 2, 3);
        assertCounts(admin, f.name(), 0, 0, 0);
        assertEquals(List.of(f.name()), names(request(admin, friends, Protocol.object().put("comparison", "EQ").put("count", 0))));
        assertEquals(List.of(e.name(), f.name()), names(request(admin, friends, Protocol.object().put("comparison", "LT").put("count", 2))));
        assertEquals(List.of(b.name(), c.name(), d.name()), names(request(admin, friends,
            Protocol.object().put("comparison", "GT").put("count", 2))));
        request(a, "FRIEND_REMOVE", userId(b.id()));
        assertCounts(admin, a.name(), 1, 2, 3);
        execute("INSERT INTO users(username,full_name,email,password_hash) "
            + "SELECT 'statpage'||i,'Same name','statpage'||i||'@example.test','fixture' FROM generate_series(1,11) i");
        execute("INSERT INTO user_roles(user_id,role_id) SELECT user_id,role_id FROM users CROSS JOIN roles "
            + "WHERE username LIKE 'statpage%' AND role_code='USER'");
        var filter = Protocol.object().put("keyword", "statpage").put("sortBy", "NAME").put("direction", "DESC");
        for (String packet : List.of(registrations, friends)) {
            var first = request(admin, packet, filter);
            assertTrue(first.path("hasNext").asBoolean());
            assertEquals(10, names(first).size());
            var last = request(admin, packet, filter.deepCopy().put("offset", 10));
            assertEquals(List.of("statpage11"), names(last));
            assertFalse(last.path("hasNext").asBoolean());
        }
    }

    private void setRegistration(User user, String instant) throws Exception {
        execute("UPDATE users SET created_at='" + instant + "' WHERE user_id=" + user.id());
    }

    private static List<String> names(JsonNode response) {
        List<String> users = new ArrayList<>();
        response.path("items").forEach(row -> users.add(row.path("username").asText()));
        return users;
    }

    private static void assertCounts(User admin, String username, long direct, long second, long total) {
        var result = request(admin, "ADMIN_LIST_FRIEND_COUNTS", Protocol.object().put("keyword", username));
        assertEquals(List.of(username), names(result));
        var row = result.at("/items/0");
        assertEquals(direct, row.path("direct_friends_count").asLong());
        assertEquals(second, row.path("friends_of_friends_count").asLong());
        assertEquals(total, row.path("network_size_including_friends_of_friends").asLong());
    }

    private User register(String name) throws Exception {
        var wire = new ChatClient("127.0.0.1", port, TIMEOUT);
        clients.add(wire);
        var changes = new LinkedBlockingQueue<JsonNode>();
        wire.onEvent(event -> {
            if ("FRIENDSHIP_CHANGED".equals(event.path("event").asText())) changes.add(event.path("payload"));
        });
        long id = wire.request("AUTH_REGISTER", Protocol.object().put("username", name)
                .put("fullName", "Full " + name).put("email", name + "@example.test")
                .put("password", "SocialTest@2026"), TIMEOUT).join().at("/result/userId").asLong();
        assertTrue(id > 0);
        return new User(id, name, wire, changes);
    }

    private static void assertChanges(User... users) throws InterruptedException {
        for (User user : users) assertEquals(Protocol.object(), user.changes().poll(10, TimeUnit.SECONDS));
    }

    private static long sendRequest(User sender, User receiver) {
        return request(sender, "FRIEND_REQUEST", userId(receiver.id())).path("requestId").asLong();
    }

    private static JsonNode incoming(User user) {
        return request(user, "FRIEND_REQUESTS_LIST", Protocol.object()).path("requests");
    }

    private static JsonNode search(User actor, User target) {
        return request(actor, "USER_SEARCH", Protocol.object().put("keyword", target.name())).path("users");
    }

    private static String relationship(User actor, User target) {
        return search(actor, target).at("/0/relationship").asText();
    }

    private static void assertCode(String expected, User user, String type, ObjectNode payload) {
        var failure = assertThrows(CompletionException.class, () -> request(user, type, payload));
        assertEquals(expected, assertInstanceOf(Protocol.Failure.class, failure.getCause()).code());
    }

    private static JsonNode request(User user, String type, ObjectNode payload) {
        return user.wire().request(type, payload, TIMEOUT).join().path("result");
    }

    private static ObjectNode userId(long id) { return Protocol.object().put("userId", id); }

    private static ObjectNode requestId(long id) { return Protocol.object().put("requestId", id); }

    private String status(long id) throws SQLException {
        try (var statement = fixture.prepareStatement("SELECT status FROM friend_requests WHERE request_id=?")) {
            statement.setLong(1, id);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private void execute(String sql) throws SQLException {
        try (var statement = fixture.createStatement()) { statement.execute(sql); }
    }

    private long count(String sql) throws SQLException {
        try (var statement = fixture.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }
}
