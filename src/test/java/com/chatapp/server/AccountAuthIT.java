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
    private int port;

    @BeforeEach void start() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        String user = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String password = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        fixture = DriverManager.getConnection(url, user, password);
        execute("CREATE SCHEMA " + schema);
        fixture.setSchema(schema);
        for (String file : new String[]{"00_database.sql", "10_users_auth.sql"}) {
            execute(Files.readString(Path.of("database/sql/schema", file)));
        }
        String scopedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        db = new DbUtil(new DatabaseConfig(scopedUrl, user, password, "org.postgresql.Driver", 3));
        var router = new MessageRouter();
        auth = new AccountAuthService(db, new PasswordHasher("argon2id"));
        auth.registerHandlers(router);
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
        client.logout(byEmail.sessionToken()).join();
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(byEmail.sessionToken()));
        assertEquals(account.userId(), auth.requireUserId(account.sessionToken()));
        assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NOT NULL"));
        assertEquals("SUCCESS,FAILED,SUCCESS", value("SELECT string_agg(login_status, ',' ORDER BY login_id) FROM login_history"));

        execute("UPDATE user_sessions SET started_at = now() - interval '12 hours' WHERE ended_at IS NULL");
        assertThrows(Protocol.Failure.class, () -> auth.requireUserId(account.sessionToken()));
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
            assertEquals("1", value("SELECT count(*) FROM user_sessions WHERE ended_at IS NOT NULL"));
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
