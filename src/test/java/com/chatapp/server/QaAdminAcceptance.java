package com.chatapp.server;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.chatapp.admin.dto.ActivityStatRow;
import com.chatapp.admin.dto.FriendStatRow;
import com.chatapp.admin.dto.RegistrationStatRow;
import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.navigation.AdminNavigator;
import com.chatapp.admin.service.AdminAuthService;
import com.chatapp.admin.service.UserManagementService;
import com.chatapp.common.config.DatabaseConfig;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.user.auth.ChatClientAuthGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.chart.XYChart;
import javafx.scene.control.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.*;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

/** Standalone QA-03 developer acceptance. Explicitly select this class with -Dit.test. */
class QaAdminAcceptance {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final ZoneOffset UTC_PLUS_SEVEN = ZoneOffset.ofHours(7);
    private static final String DEMO_PASSWORD = "DemoChat@2026";

    @Test
    void importedSubmissionWithLiveAdminUiAndSqlOracles() throws Exception {
        String url = System.getenv("CHATAPP_QA03_DB_URL");
        assertNotNull(url, "Use a fresh database installed from the standalone script/.");
        assertTrue(url.matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|localhost):\\d+/(?:data01_[a-z0-9]+_fresh|qa03_[a-z0-9_]+)"),
            "Use a dedicated loopback QA-03 database.");
        String dbUser = System.getenv("CHATAPP_TEST_DB_USERNAME");
        String dbPassword = System.getenv("CHATAPP_TEST_DB_PASSWORD");
        String initialPassword = UUID.randomUUID() + "Qa03@first";
        String newPassword = UUID.randomUUID() + "Qa03@next";
        var log = new ListAppender<ILoggingEvent>();
        var root = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        log.start();
        root.addAppender(log);
        var config = new DatabaseConfig(url, dbUser, dbPassword, "org.postgresql.Driver", 5);

        try (var sql = DriverManager.getConnection(url, dbUser, dbPassword)) {
            assertEquals(22, number(sql, "SELECT count(*) FROM pg_tables WHERE schemaname = 'public'"));
            assertEquals(5, number(sql, "SELECT count(*) FROM users"));
            long target;
            startFx();
            try (var server = new LocalServer(config);
                 var gateway = new ChatClientAuthGateway("127.0.0.1", server.port(), TIMEOUT);
                 var adminWire = server.client(); var alice = server.client();
                 var bob = server.client(); var colleague = server.client()) {
                var auth = new AdminAuthService(gateway);
                login(adminWire, "demo_admin", DEMO_PASSWORD, "ADMIN");
                try (var thirdAdmin = server.client()) {
                    for (var type : DomainRequest.values()) {
                        if (type.name().startsWith("ADMIN_")) {
                            assertEquals("INVALID_SESSION", rejected(thirdAdmin, type.name(), Protocol.object()));
                        }
                    }
                }
                target = accountActions(sql, adminWire, colleague, server, initialPassword, newPassword);
                var firstAlice = login(alice, "demo_an", DEMO_PASSWORD, "USER");
                long bobId = login(bob, "demo_binh", DEMO_PASSWORD, "USER").path("userId").asLong();
                long aliceId = firstAlice.path("userId").asLong();
                for (var type : DomainRequest.values()) {
                    if (type.name().startsWith("ADMIN_")) {
                        assertEquals("FORBIDDEN", rejected(alice, type.name(), Protocol.object()));
                    }
                }
                long group = group(alice);
                long direct = request(alice, "CHAT_OPEN", Protocol.object().put("userId", bobId))
                    .path("conversationId").asLong();
                var firstMessage = send(alice, direct, "qa03-direct-1");
                send(alice, direct, "qa03-direct-1"); // A retry must still be one stored message.
                send(alice, direct, "qa03-direct-2");
                send(alice, group, "qa03-group-1");
                send(alice, group, "qa03-group-2");
                long reportId = request(bob, "REPORT_CREATE", Protocol.object().put("reportedUserId", aliceId)
                    .put("messageId", firstMessage.path("messageId").asLong()).put("details", "QA-03 moderation"))
                    .path("reportId").asLong();
                assertTrue(reportId > 0);
                assertEquals("VALIDATION", rejected(adminWire, "ADMIN_REVIEW_SPAM_REPORT",
                    Protocol.object().put("reportId", reportId).put("decision", "DISMISS").put("reviewedBy", bobId)));
                assertEquals(0, number(sql, "SELECT count(*) FROM spam_reports WHERE report_id=? AND reviewed_by IS NOT NULL", reportId));
                assertEquals(1, number(sql, "SELECT count(*) FROM users WHERE user_id=? AND status='ACTIVE'", aliceId));
                System.out.println("QA-03 developer PASS: A1 mutations, negative enums/duplicates, password, soft-delete and TCP Admin permissions");

                // Authenticate again after the raw Admin socket has exercised the negative cases.
                var uiProfile = auth.authenticate("demo_admin", DEMO_PASSWORD).get(30, TimeUnit.SECONDS);
                var stage = fx(() -> {
                    var window = new Stage();
                    AdminNavigator.showShell(window, uiProfile, auth);
                    window.show();
                    return window;
                });
                try {
                    usersAndHistory(stage, sql, initialPassword, server);
                    navigation(stage, "#dashboardButton");
                    dashboard(stage, sql);
                    groups(stage, alice, group, bobId);
                    statistics(stage, sql, aliceId);
                    reports(stage, sql, alice, group, reportId, aliceId, uiProfile.id(), server);
                } finally {
                    fx(() -> {
                        UserManagementService.getInstance().attach(null);
                        stage.close();
                        return null;
                    });
                    auth.transport().close();
                }
            } finally {
                Platform.exit();
            }
            try (var restarted = new LocalServer(config); var admin = restarted.client(); var user = restarted.client()) {
                login(admin, "demo_admin", DEMO_PASSWORD, "ADMIN");
                assertEquals("INVALID_CREDENTIALS", rejected(user, "AUTH_LOGIN",
                    loginPayload("qa03_lifecycle", newPassword, "USER")));
                assertEquals("DELETED", request(admin, "ADMIN_GET_USER", Protocol.object().put("userId", target))
                    .path("status").asText());
                assertTrue(number(sql, "SELECT count(*) FROM login_history WHERE user_id=?", target) > 0);
                System.out.println("QA-03 developer PASS: A1 soft-deleted row and audit history survive server restart");
            }
        } finally {
            root.detachAppender(log);
            log.stop();
        }
        assertTrue(log.list.stream().noneMatch(event ->
            event.getFormattedMessage().contains(initialPassword) || event.getFormattedMessage().contains(newPassword)
                || (event.getThrowableProxy() != null
                    && (ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(event.getThrowableProxy()).contains(initialPassword)
                    || ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(event.getThrowableProxy()).contains(newPassword)))),
            "Admin lifecycle logs contain a test password");
        System.out.println("QA-03 developer PASS: test passwords absent from server/client log events");
    }

    private static long accountActions(Connection sql, ChatClient admin, ChatClient user, LocalServer server,
                                       String password, String replacement) throws Exception {
        var fields = Protocol.object().put("username", "qa03_lifecycle").put("fullName", "QA Lifecycle")
            .put("email", "qa03-life@example.test").put("gender", "OTHER").put("birthDate", "2000-01-01")
            .put("address", "QA test address").put("password", password);
        assertEquals("VALIDATION", rejected(admin, "ADMIN_CREATE_USER", fields.deepCopy().put("gender", "INVALID")));
        assertEquals(0, number(sql, "SELECT count(*) FROM users WHERE username='qa03_lifecycle'"));
        var created = request(admin, "ADMIN_CREATE_USER", fields);
        long id = created.path("user_id").asLong();
        assertTrue(id > 0);
        assertFalse(created.has("password_hash"));
        assertEquals("DUPLICATE", rejected(admin, "ADMIN_CREATE_USER", fields.deepCopy().put("email", "different@example.test")));
        assertEquals("DUPLICATE", rejected(admin, "ADMIN_CREATE_USER", fields.deepCopy().put("username", "qa03_other")));
        assertEquals("VALIDATION", rejected(admin, "ADMIN_LIST_USERS", Protocol.object().put("status", "INVALID")));
        assertEquals(1, number(sql, "SELECT count(*) FROM users WHERE username='qa03_lifecycle' OR email='qa03-life@example.test'"));
        var target = Protocol.object().put("userId", id);
        assertEquals("VALIDATION", rejected(admin, "ADMIN_LOGIN_HISTORY",
            Protocol.object().put("from", "2026-12-09T17:00:00Z").put("to", "2026-12-08T17:00:00Z")));
        assertEquals("VALIDATION", rejected(admin, "ADMIN_LOGIN_HISTORY",
            Protocol.object().put("offset", 1.5)));
        var edited = fields.deepCopy().put("userId", id).put("fullName", "QA Lifecycle Edited");
        edited.remove("password");
        assertEquals("QA Lifecycle Edited", request(admin, "ADMIN_UPDATE_USER", edited).path("full_name").asText());
        login(user, "qa03_lifecycle", password, "USER");
        request(admin, "ADMIN_LOCK_USER", target.deepCopy().put("reason", "QA lock"));
        assertEquals(0, number(sql, "SELECT count(*) FROM user_sessions WHERE user_id=? AND ended_at IS NULL", id));
        request(admin, "ADMIN_UNLOCK_USER", target);
        assertEquals(1, number(sql, "SELECT count(*) FROM users WHERE user_id=? AND status='ACTIVE'", id));
        request(admin, "ADMIN_RESET_PASSWORD", target.deepCopy().put("password", replacement));
        assertEquals(1, number(sql, """
            SELECT count(*) FROM users WHERE user_id=? AND password_hash LIKE '$argon2id$%'
                AND password_hash <> ? AND password_hash <> ?
            """, id, password, replacement));
        try (var replacementSession = server.client()) {
            assertEquals("INVALID_CREDENTIALS", rejected(replacementSession, "AUTH_LOGIN",
                loginPayload("qa03_lifecycle", password, "USER")));
            assertEquals(id, login(replacementSession, "qa03_lifecycle", replacement, "USER").path("userId").asLong());
        }
        request(admin, "ADMIN_DELETE_USER", target.deepCopy().put("reason", "QA soft delete"));
        assertEquals(1, number(sql, "SELECT count(*) FROM users WHERE user_id=? AND status='DELETED' AND deleted_at IS NOT NULL", id));
        return id;
    }

    private static void dashboard(Stage stage, Connection sql) throws Exception {
        int year = Year.now(UTC_PLUS_SEVEN).getValue();
        var registrations = monthly(sql, year, false);
        var activity = monthly(sql, year, true);
        await(() -> chart(stage, "#registrationChartPane").equals(registrations)
            && chart(stage, "#activityChartPane").equals(activity), "A6/A9 current-year SQL points");
        await(() -> hasLabel(stage, "#recentUsersList", "@demo_an")
            && stage.getScene().lookup("#newUsersList").lookupAll(".dashboard-user-row").size() > 0, "live dashboard lists");
        System.out.println("QA-03 A6 SQL = " + registrations);
        System.out.println("QA-03 A9 SQL = " + activity);
        fx(() -> {
            var scroll = (ScrollPane) stage.getScene().lookup("#contentHost").lookup(".dashboard-scroll");
            scroll.setVvalue(0.55);
            return null;
        });
        for (String id : List.of("#registrationChartPane", "#activityChartPane")) {
            await(() -> {
                var chart = (XYChart<?, ?>) stage.getScene().lookup(id).lookup(".chart");
                var axis = (javafx.scene.chart.NumberAxis) chart.getYAxis();
                return axis.getChildrenUnmodifiable().stream().filter(javafx.scene.text.Text.class::isInstance)
                    .map(javafx.scene.text.Text.class::cast).anyMatch(tick -> tick.isVisible() && "1".equals(tick.getText()));
            }, "Chart shows the integer count 1 on its vertical axis");
        }
        capture(stage, "A6-A9-charts");
        for (String id : List.of("#registrationChartPane", "#activityChartPane")) {
            fx(() -> {
                Node pane = stage.getScene().lookup(id);
                ((TextField) pane.lookup(".text-field")).setText("1990");
                fire(pane, "Xem");
                return null;
            });
        }
        var zeros = java.util.Collections.nCopies(12, 0L);
        await(() -> chart(stage, "#registrationChartPane").equals(zeros)
            && chart(stage, "#activityChartPane").equals(zeros), "A6/A9 twelve zero months");
        capture(stage, "A6-A9-empty-year");
        System.out.println("QA-03 developer PASS: A6/A9, 24 UI points match independent SQL, empty year and both live dashboard lists");
    }

    private static List<Long> monthly(Connection sql, int year, boolean active) throws Exception {
        var values = new java.util.ArrayList<Long>();
        // Read raw events one month at a time, independently from the report's SQL grouping.
        for (int month = 1; month <= 12; month++) {
            var start = YearMonth.of(year, month).atDay(1).atStartOfDay().atOffset(UTC_PLUS_SEVEN);
            var end = start.plusMonths(1);
            String source = active ? "user_sessions s JOIN users u USING (user_id)" : "users u";
            String event = active ? "s.started_at" : "u.created_at";
            values.add(number(sql, "SELECT count(DISTINCT u.user_id) FROM " + source + " WHERE "
                + (active ? "s.login_role='USER' AND " : "")
                + "u.status<>'DELETED' AND EXISTS (SELECT FROM user_roles ur JOIN roles r USING(role_id)"
                + " WHERE ur.user_id=u.user_id AND r.role_code='USER')"
                + " AND NOT EXISTS (SELECT FROM user_roles ur JOIN roles r USING(role_id)"
                + " WHERE ur.user_id=u.user_id AND r.role_code='ADMIN')"
                + " AND " + event + " >= ? AND " + event + " < ?", start, end));
        }
        return values;
    }

    private static void usersAndHistory(Stage stage, Connection sql, String password, LocalServer server) throws Exception {
        navigation(stage, "#usersButton");
        query(stage, "demo_an");
        await(() -> table(stage, "#usersTable").getItems().size() == 1
            && ((UserRow) table(stage, "#usersTable").getItems().getFirst()).getUsername().equals("demo_an"), "A1 user search");
        capture(stage, "A1-users");
        fx(() -> {
            Platform.runLater(() -> fillCreateDialog(password));
            fire(stage.getScene().getRoot(), "Thêm người dùng");
            return null;
        });
        await(() -> {
            try { return number(sql, "SELECT count(*) FROM users WHERE username='qa03_ui'") == 1; }
            catch (Exception error) { throw new IllegalStateException(error); }
        }, "A1 user created from dialog");
        try (var wire = server.client()) {
            login(wire, "qa03_ui", password, "USER");
        }
        query(stage, "demo_an");
        await(() -> table(stage, "#usersTable").getItems().size() == 1, "A1 user detail selection");
        fx(() -> { fire(stage.getScene().getRoot(), "Chi tiết"); return null; });
        await(() -> table(stage, "#friendsTable").getItems().size() > 0
            && table(stage, "#loginTable").getItems().size() > 0, "A1 detail history and friends");
        capture(stage, "A1-user-detail");
        navigation(stage, "#loginHistoryButton");
        query(stage, "qa03_ui");
        await(() -> table(stage, "#loginHistoryTable").getItems().size() == 1, "A2 new user's login history");
        assertEquals(1, number(sql, "SELECT count(*) FROM login_history WHERE username_snapshot='qa03_ui'"));
        capture(stage, "A2-login-history");
        System.out.println("QA-03 developer PASS: A1 user create/search/detail/friends/history on JavaFX and A2 system login history");
    }

    private static void fillCreateDialog(String password) {
        var pane = Window.getWindows().stream().filter(Window::isShowing).map(w -> w.getScene().getRoot())
            .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
        ((TextField) pane.lookup("#usernameField")).setText("qa03_ui");
        ((TextField) pane.lookup("#fullNameField")).setText("QA UI Account");
        ((TextField) pane.lookup("#emailField")).setText("qa03-ui@example.test");
        ((DatePicker) pane.lookup("#birthDatePicker")).setValue(LocalDate.of(2000, 1, 1));
        ((TextField) pane.lookup("#passwordField")).setText(password);
        ((TextField) pane.lookup("#confirmPasswordField")).setText(password);
        var add = pane.getButtonTypes().stream().filter(b -> b.getButtonData().isDefaultButton()).findFirst().orElseThrow();
        ((Button) pane.lookupButton(add)).fire();
    }

    private static void groups(Stage stage, ChatClient owner, long group, long member) throws Exception {
        navigation(stage, "#groupsButton");
        query(stage, "QA03 live");
        await(() -> table(stage, "#groupsTable").getItems().size() == 1, "A3 group name filter");
        fx(() -> { fire(stage.getScene().getRoot(), "Chi tiết"); return null; });
        await(() -> table(stage, "#membersTable").getItems().size() == 2
            && table(stage, "#adminsTable").getItems().size() == 1, "A3 initial members and group admin");
        request(owner, "GROUP_PROMOTE_MEMBER", Protocol.object().put("conversationId", group).put("userId", member));
        fx(() -> { fire(stage.getScene().getRoot(), "Làm mới"); return null; });
        await(() -> table(stage, "#adminsTable").getItems().size() == 2, "A3 promoted admin shown on refresh");
        capture(stage, "A3-members-and-admins");
        request(owner, "GROUP_REMOVE_MEMBER", Protocol.object().put("conversationId", group).put("userId", member));
        fx(() -> { fire(stage.getScene().getRoot(), "Làm mới"); return null; });
        await(() -> table(stage, "#membersTable").getItems().size() == 1
            && table(stage, "#adminsTable").getItems().size() == 1, "A3 removed member leaves both tables");
        System.out.println("QA-03 developer PASS: A3 live group, members and group administrators");
    }

    private static void statistics(Stage stage, Connection sql, long alice) throws Exception {
        navigation(stage, "#newUsersButton");
        query(stage, "qa03_ui");
        await(() -> table(stage, "#newUsersTable").getItems().size() == 1
            && ((RegistrationStatRow) table(stage, "#newUsersTable").getItems().getFirst())
                .user().getUsername().equals("qa03_ui"), "A5 real registration");
        capture(stage, "A5-registrations");
        navigation(stage, "#friendRelationsButton");
        query(stage, "demo_an");
        long expectedDirect = number(sql, "SELECT count(*) FROM friendships WHERE ? IN (user_low_id,user_high_id)", alice);
        // The standalone demo supplies two links, An–Binh and Binh–Chi.
        assertEquals(1, expectedDirect);
        await(() -> table(stage, "#friendCountsTable").getItems().size() == 1
            && ((FriendStatRow) table(stage, "#friendCountsTable").getItems().getFirst()).directFriends() == expectedDirect
            && ((FriendStatRow) table(stage, "#friendCountsTable").getItems().getFirst()).totalConnections() == 2,
            "A7 seed graph: An has one direct friend and two connections");
        capture(stage, "A7-friend-counts");
        navigation(stage, "#activeUsersButton");
        fx(() -> {
            var today = LocalDate.now(UTC_PLUS_SEVEN);
            ((DatePicker) stage.getScene().lookup("#fromDatePicker")).setValue(today);
            ((DatePicker) stage.getScene().lookup("#toDatePicker")).setValue(today);
            return null;
        });
        query(stage, "demo_an");
        await(() -> table(stage, "#activeUsersTable").getItems().size() == 1
            && ((ActivityStatRow) table(stage, "#activeUsersTable").getItems().getFirst()).activityCount() == 5,
            "A8 one session plus four unique stored sends");
        var row = fx(() -> (ActivityStatRow) table(stage, "#activeUsersTable").getItems().getFirst());
        assertEquals(1, row.appOpenCount());
        assertEquals(1, row.peopleChattedCount());
        assertEquals(1, row.groupsChattedCount());
        capture(stage, "A8-activity");
        activityFilter(stage, 1, 5);
        await(() -> table(stage, "#activeUsersTable").getItems().isEmpty()
            && ((Label) stage.getScene().lookup("#resultCountLabel")).getText().contains("phù hợp"), "A8 less than five");
        activityFilter(stage, 0, 5);
        await(() -> table(stage, "#activeUsersTable").getItems().size() == 1, "A8 equal to five");
        activityFilter(stage, 2, 4);
        await(() -> table(stage, "#activeUsersTable").getItems().size() == 1, "A8 greater than four");
        System.out.println("QA-03 developer PASS: A5, A7 and A8 show real registration, two-hop distinct counts and correct live events");
    }

    private static void activityFilter(Stage stage, int index, int value) throws Exception {
        fx(() -> {
            ((ComboBox<?>) stage.getScene().lookup("#comparisonFilter")).getSelectionModel().select(index);
            ((TextField) stage.getScene().lookup("#metricValueField")).setText(Integer.toString(value));
            fire(stage.getScene().getRoot(), "Áp dụng");
            return null;
        });
    }

    private static void reports(Stage stage, Connection sql, ChatClient alice, long group,
                                long report, long aliceId, long reviewer, LocalServer server) throws Exception {
        navigation(stage, "#spamReportsButton");
        fx(() -> {
            var today = LocalDate.now();
            ((DatePicker) stage.getScene().lookup("#fromDatePicker")).setValue(today);
            ((DatePicker) stage.getScene().lookup("#toDatePicker")).setValue(today);
            return null;
        });
        query(stage, "demo_an");
        await(() -> table(stage, "#reportsTable").getItems().size() == 1, "A4 report created by a User");
        fx(() -> { fire(stage.getScene().getRoot(), "Xem chi tiết"); return null; });
        await(() -> hasLabel(stage, "#reportCodeLabel", "SP-" + report), "A4 live report details");
        fx(() -> {
            ((TextArea) stage.getScene().lookup("#adminReasonArea")).setText("QA-03 test moderation");
            ((Button) stage.getScene().lookup("#lockAccountButton")).fire();
            return null;
        });
        await(() -> hasLabel(stage, "#reportStatusLabel", "Đã xử lý · Khóa"), "A4 review and lock");
        assertEquals(1, number(sql, """
            SELECT count(*) FROM spam_reports
            WHERE report_id=? AND reviewed_by=? AND reviewed_at IS NOT NULL AND status='ACTIONED' AND message_id IS NOT NULL
            """, report, reviewer));
        assertEquals(1, number(sql, "SELECT count(*) FROM users WHERE user_id=? AND status='LOCKED'", aliceId));
        assertEquals(0, number(sql, "SELECT count(*) FROM user_sessions WHERE user_id=? AND ended_at IS NULL", aliceId));
        assertThrows(CompletionException.class, () -> send(alice, group, "qa03-blocked"));
        assertEquals(0, number(sql, "SELECT count(*) FROM messages WHERE sender_id=? AND client_message_id='qa03-blocked'", aliceId));
        try (var check = server.client()) {
            assertEquals("ACCOUNT_LOCKED", rejected(check, "AUTH_LOGIN", loginPayload("demo_an", DEMO_PASSWORD, "USER")));
        }
        capture(stage, "A4-report-locked");
        System.out.println("QA-03 developer PASS: A4 reviewed by session Admin, evidence preserved and live chat revoked");
    }

    private static long group(ChatClient owner) {
        var payload = Protocol.object().put("groupName", "QA03 live");
        payload.putArray("memberUsernames").add("demo_binh");
        return request(owner, "GROUP_CREATE", payload).path("conversationId").asLong();
    }

    private static JsonNode send(ChatClient client, long conversation, String key) {
        return request(client, "CHAT_SEND", Protocol.object().put("conversationId", conversation)
            .put("clientMessageId", key).put("text", "QA-03 message"));
    }

    private static JsonNode login(ChatClient wire, String user, String password, String role) {
        return request(wire, "AUTH_LOGIN", loginPayload(user, password, role));
    }

    private static ObjectNode loginPayload(String user, String password, String role) {
        return Protocol.object().put("identifier", user).put("password", password).put("role", role);
    }

    private static JsonNode request(ChatClient wire, String type, ObjectNode body) {
        return wire.request(type, body, TIMEOUT).join().path("result");
    }

    private static String rejected(ChatClient wire, String type, ObjectNode body) {
        var error = assertThrows(CompletionException.class, () -> request(wire, type, body));
        return assertInstanceOf(Protocol.Failure.class, error.getCause()).code();
    }

    private static long number(Connection db, String sql, Object... values) throws Exception {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }

    private static void startFx() throws Exception {
        var started = new CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); started.countDown(); });
        assertTrue(started.await(60, TimeUnit.SECONDS));
    }

    private static void navigation(Stage stage, String id) throws Exception {
        fx(() -> { ((Button) stage.getScene().lookup(id)).fire(); return null; });
    }

    private static void query(Stage stage, String keyword) throws Exception {
        fx(() -> {
            ((TextField) stage.getScene().lookup("#keywordField")).setText(keyword);
            fire(stage.getScene().getRoot(), "Áp dụng");
            return null;
        });
    }

    private static void fire(Node root, String text) {
        root.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
            .filter(button -> text.equals(button.getText())).findFirst().orElseThrow().fire();
    }

    private static TableView<?> table(Stage stage, String id) {
        return (TableView<?>) stage.getScene().lookup(id);
    }

    private static boolean hasLabel(Stage stage, String id, String text) {
        var node = stage.getScene().lookup(id);
        return node instanceof Label label ? text.equals(label.getText()) : node != null
            && node.lookupAll(".label").stream().filter(Label.class::isInstance).map(Label.class::cast)
                .anyMatch(label -> text.equals(label.getText()));
    }

    private static List<Long> chart(Stage stage, String id) {
        var chart = (XYChart<?, ?>) stage.getScene().lookup(id).lookup(".chart");
        if (chart == null) return List.of();
        return chart.getData().getFirst().getData().stream().map(p -> ((Number) p.getYValue()).longValue()).toList();
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(90, TimeUnit.SECONDS);
    }

    private static void await(BooleanSupplier ready, String description) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        do {
            if (fx(ready::getAsBoolean)) return;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail(description);
    }

    private static void capture(Stage stage, String name) throws Exception {
        String folder = System.getenv("QA03_EVIDENCE");
        if (folder == null) return;
        var path = Files.createDirectories(Path.of(folder));
        var image = fx(() -> stage.getScene().snapshot(null));
        var buffered = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < buffered.getHeight(); y++) {
            for (int x = 0; x < buffered.getWidth(); x++) buffered.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        }
        assertTrue(ImageIO.write(buffered, "png", path.resolve(name + ".png").toFile()));
    }

    private static final class LocalServer implements AutoCloseable {
        private final DbUtil db;
        private final ChatServer server;
        private final CompletableFuture<Void> worker;
        private final int port;

        LocalServer(DatabaseConfig config) throws Exception {
            db = new DbUtil(config);
            var listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
            port = listener.getLocalPort();
            var router = new MessageRouter();
            var auth = new AccountAuthService(db, new PasswordHasher("argon2id"));
            var sessions = auth.registerHandlers(router, Duration.ofMinutes(5), Clock.systemUTC());
            var chat = new ChatService(db);
            new GroupHandler(auth, new GroupService(db), sessions).registerHandlers(router);
            new SpamReportHandler(auth, new SpamReportService(db)).registerHandlers(router);
            new DirectMessageHandler(chat, sessions).registerHandlers(router);
            new GroupMessageHandler(chat, sessions).registerHandlers(router);
            server = new ChatServer(listener, router);
            worker = CompletableFuture.runAsync(() -> {
                try { server.serve(); }
                catch (Exception error) { throw new CompletionException(error); }
            });
        }

        int port() { return port; }

        ChatClient client() throws Exception { return new ChatClient("127.0.0.1", port, TIMEOUT); }

        @Override public void close() throws Exception {
            try {
                server.close();
                worker.get(15, TimeUnit.SECONDS);
            } finally {
                db.close();
            }
        }
    }
}
