package com.chatapp.server;

import com.chatapp.admin.service.AdminAuthService;
import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.user.auth.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class AccountAuthIT {
    private static final String PASSWORD = "Socket test password";
    private static final String EMAIL = "account@example.test";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final String schema = "auth_" + UUID.randomUUID().toString().replace("-", "");
    private Connection fixture;
    private DbUtil db;
    private ChatServer server;
    private CompletableFuture<Void> serving;
    private ChatClientAuthGateway client;
    private AccountAuthService auth;
    private ServerSessionManager sessions;
    private final java.util.concurrent.atomic.AtomicLong seconds = new java.util.concurrent.atomic.AtomicLong();
    private int port;

    @BeforeEach void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        String user = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String password = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        fixture = DriverManager.getConnection(url, user, password);
        execute("CREATE SCHEMA " + schema);
        fixture.setSchema(schema);
        for (String file : new String[]{"00_database.sql", "10_users_auth.sql", "20_social.sql"}) {
            execute(Files.readString(Path.of("database/sql/schema", file)));
        }
        String scopedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        db = new DbUtil(new DatabaseConfig(scopedUrl, user, password, "org.postgresql.Driver", 3));
        var router = new MessageRouter();
        auth = new AccountAuthService(db, new PasswordHasher("argon2id"));
        var clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return java.time.Clock.fixed(instant(), zone); }
            public java.time.Instant instant() { return java.time.Instant.ofEpochSecond(seconds.get()); }
        };
        sessions = auth.registerHandlers(router, Duration.ofSeconds(120), clock);
        router.register("TEST_ACTION", (payload, peer) -> {
            var result = Protocol.object().put("actor", router.authenticatedUserId(peer));
            peer.send("ACTION_DONE", result);
            return result;
        });
        router.register("ADMIN_TEST_ACTION", (payload, peer) -> Protocol.object());
        var listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        port = listener.getLocalPort();
        server = new ChatServer(listener, router);
        serving = CompletableFuture.runAsync(() -> {
            try { server.serve(); } catch (IOException ex) { throw new UncheckedIOException(ex); }
        });
        client = gateway();
    }

    @AfterEach void stop() throws Exception {
        if (client != null) client.close();
        if (server != null) server.close();
        if (serving != null) serving.get(5, TimeUnit.SECONDS);
        if (db != null) db.close();
        if (fixture != null) {
            try (Connection cleanup = fixture; var statement = cleanup.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    @Test void registerLoginLogoutAndAuditOverTcp() throws Exception {
        var account = register("Tester", EMAIL);
        assertEquals("USER", account.role());
        assertEquals(account.userId(), auth.requireUserId(account.sessionToken()));
        assertTrue(value("SELECT password_hash FROM users").startsWith("$argon2id$"));
        assertEquals("USER", value("SELECT role_code FROM user_roles JOIN roles USING(role_id)"));
        assertEquals("DUPLICATE", rejection(() -> register("Tester", "different@example.test")));
        assertEquals("DUPLICATE", rejection(() -> register("Different", EMAIL)));
        assertEquals("1", value("SELECT count(*) FROM user_sessions"));

        assertEquals("INVALID_CREDENTIALS", rejection(() -> login("tester", PASSWORD)));
        assertEquals("INVALID_CREDENTIALS", rejection(() -> login("Tester", "wrong")));
        var byEmail = login(" " + EMAIL + " ", PASSWORD);
        assertNotEquals(account.sessionToken(), byEmail.sessionToken());
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(account.sessionToken()));
        client.logout(byEmail.sessionToken()).join();
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(byEmail.sessionToken()));
        assertEquals("2", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NOT NULL"));
        assertEquals("SUCCESS,FAILED,SUCCESS", value("SELECT string_agg(login_status, ',' ORDER BY login_id) FROM login_history"));

        var renewed = login(EMAIL, PASSWORD);
        execute("UPDATE user_sessions SET started_at = now() - interval '12 hours' WHERE ended_at IS NULL");
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(renewed.sessionToken()));
    }

    @Test void passwordChangeVerifiesCurrentPasswordAndRevokesSessionsOverTcp() throws Exception {
        var replaced = register("Tester", EMAIL);
        String next = " New socket password ";
        try (var wire = new ChatClient("127.0.0.1", port, TIMEOUT)) {
            assertEquals("INVALID_SESSION", passwordChangeFailure(wire, PASSWORD, next));
            var login = wire.request("AUTH_LOGIN",
                    Protocol.object().put("identifier", EMAIL).put("password", PASSWORD), TIMEOUT).join();
            String current = login.at("/result/sessionToken").textValue();
            String previousHash = value("SELECT password_hash FROM users");

            assertEquals("INVALID_CREDENTIALS", passwordChangeFailure(wire, "wrong password", next));
            assertEquals("VALIDATION", passwordChangeFailure(wire, PASSWORD, "short"));
            assertEquals(previousHash, value("SELECT password_hash FROM users"));
            assertEquals(replaced.userId(), auth.requireUserId(current));

            var reply = wire.request("AUTH_PASSWORD_CHANGE",
                    Protocol.object().put("currentPassword", PASSWORD).put("newPassword", next), TIMEOUT).join();
            assertTrue(reply.path("ok").booleanValue());
            assertTrue(reply.path("result").isEmpty());
            String storedHash = value("SELECT password_hash FROM users");
            assertTrue(storedHash.startsWith("$argon2id$"));
            assertNotEquals(next, storedHash);
            assertNotEquals(previousHash, storedHash);
            assertEquals("0", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
            assertThrows(Protocol.Failure.class, () -> auth.requireUserId(current));
            assertThrows(Protocol.Failure.class, () -> auth.requireUserId(replaced.sessionToken()));
        }
        assertEquals("INVALID_CREDENTIALS", rejection(() -> login(EMAIL, PASSWORD)));
        assertEquals("INVALID_CREDENTIALS", rejection(() -> login(EMAIL, next.trim())));
        assertEquals(replaced.userId(), login(EMAIL, next).userId());
    }

    @Test void failedPasswordSessionRevocationRollsBackHash() throws Exception {
        register("Tester", EMAIL);
        try (var wire = new ChatClient("127.0.0.1", port, TIMEOUT)) {
            var login = wire.request("AUTH_LOGIN",
                    Protocol.object().put("identifier", EMAIL).put("password", PASSWORD), TIMEOUT).join();
            String current = login.at("/result/sessionToken").textValue();
            String previousHash = value("SELECT password_hash FROM users");
            execute("""
                    ALTER TABLE user_sessions ADD CONSTRAINT force_revoke_failure
                    CHECK (ended_at IS NULL) NOT VALID
                    """);

            assertEquals("DATABASE", passwordChangeFailure(wire, PASSWORD, "new socket password"));
            assertEquals(previousHash, value("SELECT password_hash FROM users"));
            assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
            assertTrue(wire.request("HEARTBEAT", Protocol.object(), TIMEOUT).join().path("ok").booleanValue());
            assertNotNull(current);
        }
    }

    private static String passwordChangeFailure(ChatClient wire, String current, String next) {
        var failure = assertThrows(CompletionException.class, () -> wire.request("AUTH_PASSWORD_CHANGE",
                Protocol.object().put("currentPassword", current).put("newPassword", next), TIMEOUT).join());
        return assertInstanceOf(Protocol.Failure.class, failure.getCause()).code();
    }

    @Test void loginRequiresDatabaseRoleAndActiveStatusForBothClients() throws Exception {
        var account = register("Tester", EMAIL);
        try (var adminGateway = gateway()) {
            var admin = new AdminAuthService(adminGateway);
            assertEquals("INVALID_CREDENTIALS", rejection(() -> admin.authenticate("Tester", PASSWORD).join()));
            assertEquals("1", value("SELECT count(*) FROM user_sessions"));
            execute("UPDATE user_roles SET role_id = (SELECT role_id FROM roles WHERE role_code = 'ADMIN')");
            assertEquals("INVALID_CREDENTIALS", rejection(() -> login("Tester", PASSWORD)));
            var profile = admin.authenticate("Tester", PASSWORD).join();
            assertEquals(account.userId(), profile.id());
            assertEquals(EMAIL, profile.email());
            admin.logout().join();
            assertEquals("2", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NOT NULL"));
        }
        execute("UPDATE users SET status = 'LOCKED'");
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(account.sessionToken()));
        client.logout(account.sessionToken()).join();
        assertEquals("0", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
        assertEquals("INVALID_CREDENTIALS", rejection(() -> client.login(new LoginRequest(EMAIL, PASSWORD), "ADMIN").join()));
        assertEquals("LOCKED", value("SELECT login_status FROM login_history ORDER BY login_id DESC LIMIT 1"));
        execute("UPDATE users SET status = 'DELETED', deleted_at = now()");
        assertEquals("INVALID_CREDENTIALS", rejection(() -> client.login(new LoginRequest(EMAIL, PASSWORD), "ADMIN").join()));
        assertEquals("FAILED", value("SELECT login_status FROM login_history ORDER BY login_id DESC LIMIT 1"));
        assertEquals("2", value("SELECT count(*) FROM user_sessions"));
    }

    @Test void registrationValidatesUntrustedSocketPayload() throws Exception {
        assertEquals("VALIDATION", rejection(() -> register("x", EMAIL)));
        try (var wire = new ChatClient("127.0.0.1", port, TIMEOUT)) {
            var payload = Protocol.object().put("fullName", "Test User").put("username", "Tester")
                .put("email", EMAIL).put("password", PASSWORD).put("role", "ADMIN");
            var failure = assertThrows(CompletionException.class, () -> wire.request("AUTH_REGISTER", payload, TIMEOUT).join());
            assertEquals("VALIDATION", ((Protocol.Failure) failure.getCause()).code());
        }
        assertEquals("0", value("SELECT count(*) FROM users"));
    }

    @Test void failedSessionCreationRollsBackRegistrationAndConcurrentDuplicatesCreateOneAccount() throws Exception {
        execute("ALTER TABLE login_history ADD CONSTRAINT test_reject_success CHECK (login_status <> 'SUCCESS')");
        assertEquals("DATABASE", rejection(() -> register("Tester", EMAIL)));
        for (String table : new String[]{"users", "user_roles", "user_sessions", "login_history"})
            assertEquals("0", value("SELECT count(*) FROM " + table));
        execute("ALTER TABLE login_history DROP CONSTRAINT test_reject_success");

        var request = new RegisterRequest("Test User", "Tester", EMAIL, PASSWORD, PASSWORD);
        var first = client.register(request);
        var second = client.register(request);
        int successes = 0;
        for (var attempt : java.util.List.of(first, second)) {
            try {
                assertEquals("USER", attempt.join().role());
                successes++;
            } catch (CompletionException failure) {
                assertEquals("DUPLICATE", assertInstanceOf(AuthFailure.class, failure.getCause()).code());
            }
        }
        assertEquals(1, successes);
        assertEquals("1", value("SELECT count(*) FROM user_sessions"));
    }

    private ChatClientAuthGateway gateway() { return new ChatClientAuthGateway("127.0.0.1", port, TIMEOUT); }

    @Test void secondDeviceReplacesFirstAndLockRevokesTheOpenSocket() throws Exception {
        var first = register("Tester", EMAIL);
        try (var a = client.takeConnection(first.sessionToken()); var other = gateway()) {
            var replaced = new CompletableFuture<Void>();
            a.observe(state -> {
                if (state == com.chatapp.common.network.HeartbeatTask.State.REPLACED) replaced.complete(null);
            });
            assertEquals("INVALID_CREDENTIALS", rejection(() -> other.login(new LoginRequest(EMAIL, "wrong")).join()));
            assertEquals(first.userId(), a.request("TEST_ACTION", Protocol.object()).join().at("/result/actor").asLong());
            var second = other.login(new LoginRequest(EMAIL, PASSWORD)).join();
            try (var b = other.takeConnection(second.sessionToken())) {
                replaced.get(5, TimeUnit.SECONDS);
                a.close();
                assertEquals(first.userId(), b.request("TEST_ACTION", Protocol.object()).join().at("/result/actor").asLong());
                assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
                assertThrows(Protocol.Failure.class, () -> auth.requireUserId(first.sessionToken()));
                var denied = assertThrows(CompletionException.class, () -> b.request("ADMIN_TEST_ACTION", Protocol.object()).join());
                assertEquals("FORBIDDEN", ((Protocol.Failure) denied.getCause()).code());
                var revoked = new CompletableFuture<Void>();
                b.observe(state -> {
                    if (state == com.chatapp.common.network.HeartbeatTask.State.INVALID) revoked.complete(null);
                });
                execute("UPDATE users SET status = 'LOCKED'");
                revoked.get(5, TimeUnit.SECONDS);
                assertThrows(CompletionException.class, () -> b.request("TEST_ACTION", Protocol.object()).join());
                execute("UPDATE users SET status = 'ACTIVE'");
                assertThrows(Protocol.Failure.class, () -> auth.requireUserId(second.sessionToken()));
            }
        }
    }

    @Test void concurrentSuccessfulPasswordChecksLeaveOneUsableToken() throws Exception {
        register("Tester", EMAIL);
        try (var a = gateway(); var b = gateway()) {
            var credentials = new LoginRequest("Tester", PASSWORD);
            var first = a.login(credentials);
            var second = b.login(credentials);
            CompletableFuture.allOf(first, second).handle((ignored, failure) -> null).join();
            int valid = 0;
            for (var result : java.util.List.of(first, second)) {
                try {
                    auth.requireUserId(result.join().sessionToken());
                    valid++;
                } catch (Protocol.Failure invalid) {
                    assertEquals("INVALID_SESSION", invalid.code());
                } catch (CompletionException superseded) {
                    // A later commit can replace the first socket before its response is delivered.
                    assertInstanceOf(AuthFailure.class, superseded.getCause());
                }
            }
            assertEquals(1, valid);
            assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL"));
            assertEquals("3", value("SELECT count(*) FROM login_history WHERE login_status='SUCCESS'"));
        }
    }

    @Test void migrationKeepsNewestLegacySessionAndCanBeReplayed() throws Exception {
        register("Tester", EMAIL);
        execute("DROP INDEX uq_sessions_one_open");
        execute("ALTER TABLE user_sessions DROP COLUMN login_role");
        execute("""
            INSERT INTO user_sessions(user_id,started_at,last_seen_at)
            SELECT user_id, now() - interval '1 hour', now() - interval '1 hour' FROM users
            """);
        String sql = Files.readString(Path.of("script/migrations/003_single_session.sql"))
            .lines().filter(line -> !line.startsWith("\\")).collect(java.util.stream.Collectors.joining("\n"));
        execute(sql);
        execute(sql);
        assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NULL AND login_role='USER'"));
        assertEquals("true", value("SELECT (ended_at IS NOT NULL)::text FROM user_sessions ORDER BY started_at LIMIT 1"));
    }

    @Test void timedOutSocketResumesSameTokenAndDeliversEachEventOnce() throws Exception {
        var account = register("Tester", EMAIL);
        try (var transport = client.takeConnection(account.sessionToken())) {
            var states = new java.util.concurrent.LinkedBlockingQueue<com.chatapp.common.network.HeartbeatTask.State>();
            transport.observe(states::add);
            assertEquals(com.chatapp.common.network.HeartbeatTask.State.ONLINE, states.take());
            var seen = new java.util.concurrent.LinkedBlockingQueue<Long>();
            transport.onEvent(event -> {
                if ("ACTION_DONE".equals(event.path("event").asText())) seen.add(event.at("/payload/actor").asLong());
            });
            for (int i = 0; i < 3; i++) {
                transport.request("HEARTBEAT", Protocol.object()).join();
                seconds.addAndGet(120);
                sessions.expire();
                assertEquals(com.chatapp.common.network.HeartbeatTask.State.RECONNECTING, states.poll(5, TimeUnit.SECONDS));
                assertEquals(com.chatapp.common.network.HeartbeatTask.State.ONLINE, states.poll(10, TimeUnit.SECONDS));
                transport.request("TEST_ACTION", Protocol.object()).join();
                assertEquals(account.userId(), seen.poll(5, TimeUnit.SECONDS));
            }
            assertNull(seen.poll(200, TimeUnit.MILLISECONDS));
            assertEquals("1", value("SELECT count(*) FROM user_sessions"));
        }
    }

    @Test void onlyPermittedFriendsSeePresence() throws Exception {
        var first = register("Tester", EMAIL);
        try (var viewer = client.takeConnection(first.sessionToken()); var friend = gateway(); var outsider = gateway()) {
            var visible = friend.register(new RegisterRequest("Friend User", "Friend", "f@example.test", PASSWORD, PASSWORD)).join();
            outsider.register(new RegisterRequest("Third User", "Other", "o@example.test", PASSWORD, PASSWORD)).join();
            execute("INSERT INTO friendships(user_low_id,user_high_id) VALUES (" + first.userId() + "," + visible.userId() + ")");
            var list = viewer.request("PRESENCE_LIST", Protocol.object()).join().at("/result/onlineFriends");
            assertEquals(1, list.size());
            assertEquals("Friend", list.get(0).path("username").asText());
            var offline = new CompletableFuture<Void>();
            viewer.onEvent(event -> {
                if ("PRESENCE_CHANGED".equals(event.path("event").asText())
                    && visible.userId() == event.at("/payload/userId").asLong()
                    && !event.at("/payload/online").asBoolean()) offline.complete(null);
            });
            friend.close();
            offline.get(5, TimeUnit.SECONDS);
            execute("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (" + visible.userId() + "," + first.userId() + ")");
            try (var again = gateway()) {
                again.login(new LoginRequest("Friend", PASSWORD)).join();
                assertEquals(0, viewer.request("PRESENCE_LIST", Protocol.object()).join().at("/result/onlineFriends").size());
            }
        }
    }

    private AuthResult register(String username, String email) {
        return client.register(new RegisterRequest("Test User", username, email, PASSWORD, PASSWORD)).join();
    }

    private AuthResult login(String identifier, String password) {
        return client.login(new LoginRequest(identifier, password)).join();
    }

    private static String rejection(Runnable action) {
        var failure = assertThrows(CompletionException.class, action::run);
        return assertInstanceOf(AuthFailure.class, failure.getCause()).code();
    }

    private void execute(String sql) throws Exception {
        try (var statement = fixture.createStatement()) { statement.execute(sql); }
    }

    private String value(String sql) throws Exception {
        try (var statement = fixture.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }
}
