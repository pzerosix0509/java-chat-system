package com.chatapp.common.config;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.admin.AdminApp;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.server.ChatServer;
import com.chatapp.server.MessageRouter;
import com.chatapp.user.UserApp;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.controller.ChatController;
import com.chatapp.user.controller.GroupChatController;
import com.chatapp.user.controller.GroupListController;
import com.chatapp.user.controller.GroupSettingsController;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.FriendRequestService.Incoming;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Opt-in real JavaFX startup. Linux CI runs this profile under Xvfb. */
@Tag("ui")
class JavaFxBootstrapIT {
    private static boolean toolkitStarted;

    @BeforeAll
    static void startToolkit() throws Exception {
        try {
            Platform.runLater(() -> { });
            return; // Toolkit already initialized by another UI test class.
        } catch (IllegalStateException notStarted) {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(() -> {
                Platform.setImplicitExit(false);
                toolkitStarted = true;
                started.countDown();
            });
            assertTrue(started.await(20, TimeUnit.SECONDS), "JavaFX toolkit did not start");
        }
    }

    @AfterAll
    static void stopToolkit() {
        if (toolkitStarted) {
            Platform.exit();
        }
    }

    @Test
    void adminStartsWithResourceConfigAndRealLoginFxml() throws Exception {
        var app = new AdminApp();
        app.init();
        assertNotNull(app.getAppConfig().server());
        onFxThread(() -> {
            Stage stage = new Stage();
            try {
                app.start(stage);
                assertTrue(stage.isShowing());
                assertNotNull(stage.getScene().getRoot());
            } finally {
                stage.close();
            }
        });
    }

    @Test
    void userStartsWithResourceConfigAndRealLoginFxml() throws Exception {
        var app = new UserApp();
        app.init();
        assertNotNull(app.getAppConfig().server());
        onFxThread(() -> {
            Stage stage = new Stage();
            try {
                app.start(stage);
                assertTrue(stage.isShowing());
                assertNotNull(stage.getScene().getRoot());
            } finally {
                stage.close();
            }
        });
    }

    @Test
    void userShellAndNavigationFxmlLoadWithoutNetwork() throws Exception {
        onFxThread(() -> {
            FXMLLoader shell = UserNavigator.createLoader(
                UserRoute.MAIN_LAYOUT.getFxmlPath()
            );
            assertNotNull(shell.load());
            assertNotNull(shell.getController());

            for (UserRoute route : List.of(
                 UserRoute.CHAT,
                 UserRoute.FRIENDS,
                 UserRoute.FRIEND_REQUESTS,
                 UserRoute.ONLINE_FRIENDS,
                 UserRoute.SEARCH_USERS,
                 UserRoute.GROUPS,
                 UserRoute.CREATE_GROUP,
                 UserRoute.GROUP_SETTINGS,
                 UserRoute.PROFILE,
                UserRoute.CHANGE_PASSWORD
            )) {
                Parent page = UserNavigator.createLoader(route.getFxmlPath()).load();
                assertNotNull(page, "FXML failed: " + route.getFxmlPath());
            }
        });
    }

    @Test
    void chatOpensPeerProfileAndSpamReportWithoutReplacingConversation() throws Exception {
        var requestedFriend = new CompletableFuture<Long>();
        var submittedReport = new CompletableFuture<JsonNode>();
        var router = new MessageRouter();
        router.register("HEARTBEAT", (payload, events) -> Protocol.object());
        router.register("AUTH_RESUME", (payload, events) -> Protocol.object());
        router.register("CHAT_LIST", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("conversations").addObject()
                    .put("conversationId", 7).put("peerId", 23).put("username", "bob");
            return response;
        });
        router.register("CHAT_HISTORY", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("messages");
            return response;
        });
        router.register("FRIEND_PROFILE_GET", (payload, events) -> {
            requestedFriend.complete(payload.path("friendId").asLong());
            return Protocol.object().put("username", "bob").put("fullName", "Bob")
                    .put("email", "bob@example.test").put("gender", "OTHER");
        });
        router.register("REPORT_CREATE", (payload, events) -> {
            submittedReport.complete(payload);
            return Protocol.object().put("reportId", 42);
        });

        var loader = UserNavigator.createLoader(UserRoute.CHAT.getFxmlPath());
        var session = UserSession.instance();
        var owner = new AtomicReference<Stage>();
        var popup = new AtomicReference<Stage>();
        Duration timeout = Duration.ofSeconds(5);
        try (var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
             var server = new ChatServer(listener, router)) {
            var serving = CompletableFuture.runAsync(() -> {
                try { server.serve(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            try {
                int port = listener.getLocalPort();
                var wire = new ChatClient("127.0.0.1", port, timeout);
                onFxThread(() -> {
                    session.set(new AuthResult("test", 2, "alice", "Alice", "USER"));
                    session.attach(new HeartbeatTask(wire, "127.0.0.1", port, "test", timeout, 60));
                    Stage stage = new Stage();
                    owner.set(stage);
                    stage.setScene(new Scene(loader.load(), 1100, 720));
                    stage.show();
                });

                var conversations = (ListView<?>) loader.getNamespace().get("conversationList");
                var composer = (TextField) loader.getNamespace().get("messageInput");
                var reportButton = (Button) loader.getNamespace().get("reportSpamButton");
                awaitFx(() -> conversations.getItems().size() == 1);
                onFxThread(() -> {
                    conversations.getSelectionModel().select(0);
                    composer.setText("Bản nháp");
                    ((Button) loader.getNamespace().get("viewProfileButton")).fire();
                    popup.set(Window.getWindows().stream()
                            .filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(stage -> stage.getOwner() == owner.get()).findFirst().orElseThrow());
                    assertEquals(Modality.WINDOW_MODAL, popup.get().getModality());
                });
                assertEquals(23L, requestedFriend.get(5, TimeUnit.SECONDS));
                awaitFx(() -> popup.get().getScene().lookup("#displayNameLabel") instanceof Label name
                        && "Bob".equals(name.getText()));
                onFxThread(() -> {
                    assertFalse(popup.get().getScene().lookup("#profileNavigation").isVisible());
                    assertFalse(popup.get().getScene().lookup("#profileEditActions").isVisible());
                    popup.get().close();
                    assertSame(loader.getRoot(), owner.get().getScene().getRoot());
                    assertEquals(0, conversations.getSelectionModel().getSelectedIndex());
                    assertEquals("Bản nháp", composer.getText());

                    reportButton.fire();
                    popup.set(Window.getWindows().stream()
                            .filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(stage -> stage.getOwner() == owner.get()).findFirst().orElseThrow());
                    assertEquals(Modality.WINDOW_MODAL, popup.get().getModality());
                    var form = popup.get().getScene();
                    var username = (TextField) form.lookup("#reportedUsernameField");
                    assertEquals("bob", username.getText());
                    assertTrue(username.isDisabled());
                    ((Button) form.lookup("#cancelButton")).fire();
                    assertFalse(popup.get().isShowing());

                    reportButton.fire();
                    popup.set(Window.getWindows().stream()
                            .filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(stage -> stage.getOwner() == owner.get()).findFirst().orElseThrow());
                    var reopenedForm = popup.get().getScene();
                    ((TextArea) reopenedForm.lookup("#detailsArea")).setText("Tin nhắn rác");
                    ((Button) reopenedForm.lookup("#submitButton")).fire();
                });
                var report = submittedReport.get(5, TimeUnit.SECONDS);
                assertEquals("bob", report.path("reportedUsername").asText());
                assertEquals("Tin nhắn rác", report.path("details").asText());
                awaitFx(() -> ((Label) popup.get().getScene().lookup("#statusLabel")).getText().contains("#42"));
                onFxThread(() -> {
                    ((Button) popup.get().getScene().lookup("#cancelButton")).fire();
                    assertFalse(popup.get().isShowing());
                    assertSame(loader.getRoot(), owner.get().getScene().getRoot());
                    assertEquals("Bản nháp", composer.getText());

                    var standalone = UserNavigator.createLoader(UserRoute.SPAM_REPORT.getFxmlPath());
                    standalone.load();
                    var username = (TextField) standalone.getNamespace().get("reportedUsernameField");
                    assertFalse(username.isDisabled());
                    assertTrue(username.getText().isEmpty());
                });
            } finally {
                onFxThread(() -> {
                    if (loader.getController() instanceof ChatController chat) chat.close();
                    if (owner.get() != null) owner.get().close();
                    session.clear();
                });
                server.close();
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void adminManagementScreensLoadWithExpectedControls() throws Exception {
        onFxThread(() -> {
            var root = FXMLLoader.<Parent>load(AdminApp.class.getResource("/fxml/admin/user_management.fxml"));
            var scene = new javafx.scene.Scene(root);
            root.applyCss();
            var order = (javafx.scene.control.ComboBox<?>) scene.lookup("#sortDirectionFilter");
            assertNotNull(order);
            assertNull(order.getValue());
            assertEquals("Mặc định", order.getPromptText());
            assertEquals(List.of("Tăng dần", "Giảm dần"), order.getItems());
            assertTrue(root.lookupAll(".button").stream().anyMatch(node ->
                node instanceof javafx.scene.control.Button button && "Áp dụng".equals(button.getText())
                    && button.getGraphic() instanceof org.kordamp.ikonli.javafx.FontIcon));
            for (String file : List.of("user_detail", "user_form", "login_history")) {
                assertNotNull(FXMLLoader.load(AdminApp.class.getResource("/fxml/admin/" + file + ".fxml")));
            }
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void friendRequestPageFiltersUsernameAndFullNameAndTracksSelection() throws Exception {
        onFxThread(() -> {
            var loader = UserNavigator.createLoader(UserRoute.FRIEND_REQUESTS.getFxmlPath());
            loader.load();
            var table = (TableView<Incoming>) loader.getNamespace().get("requestsTable");
            var filter = (TextField) loader.getNamespace().get("filterField");
            var accept = (Button) loader.getNamespace().get("acceptButton");
            var reject = (Button) loader.getNamespace().get("rejectButton");
            var sent = OffsetDateTime.parse("2026-12-01T09:00:00+07:00");
            var first = new Incoming(1, 2, "account_one", "Nguyễn An", sent);
            var second = new Incoming(2, 3, "account_two", "Trần Bình", sent);
            var filtered = (FilteredList<Incoming>) table.getItems();
            var source = (ObservableList<Incoming>) filtered.getSource();
            source.setAll(first, second);

            filter.setText("  NGUYỄN  ");
            assertEquals(List.of(first), table.getItems());
            assertTrue(accept.isDisabled());
            table.getSelectionModel().select(first);
            assertFalse(accept.isDisabled());
            assertFalse(reject.isDisabled());

            filter.setText("ACCOUNT_TWO");
            assertEquals(List.of(second), table.getItems());
            filter.setText("no match");
            assertTrue(table.getItems().isEmpty());
            assertTrue(accept.isDisabled());
            assertTrue(reject.isDisabled());
            filter.clear();
            assertEquals(List.of(first, second), table.getItems());
        });
    }

    @Test
    void groupScreensRefreshWhenMembershipEndsAndWhenRestored() throws Exception {
        var joined = new AtomicBoolean(true);
        var admin = new AtomicBoolean(false);
        var peer = new CompletableFuture<MessageRouter.Events>();
        var router = new MessageRouter();
        router.register("HEARTBEAT", (payload, events) -> Protocol.object());
        router.register("AUTH_RESUME", (payload, events) -> Protocol.object());
        router.register("GROUP_LIST", (payload, events) -> {
            peer.complete(events);
            var response = Protocol.object();
            var groups = response.putArray("groups");
            if (joined.get()) {
                groups.addObject().put("conversationId", 7).put("groupName", "Study")
                        .put("createdAt", "2026-12-01").put("memberCount", 2).put("creatorId", 1)
                        .put("creatorUsername", "owner").put("role", admin.get() ? "ADMIN" : "MEMBER")
                        .put("encrypted", false);
            }
            return response;
        });
        router.register("GROUP_MEMBERS", (payload, events) -> {
            if (!joined.get()) throw new Protocol.Failure("FORBIDDEN", "Membership ended");
            var response = Protocol.object();
            var members = response.putArray("members");
            members.addObject().put("userId", 1).put("username", "owner").put("fullName", "Owner")
                    .put("role", "ADMIN").put("joinedAt", "2026-12-01").put("online", true);
            members.addObject().put("userId", 2).put("username", "bob").put("fullName", "Bob")
                    .put("role", admin.get() ? "ADMIN" : "MEMBER").put("joinedAt", "2026-12-01").put("online", true);
            return response;
        });
        router.register("CHAT_HISTORY", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("messages").addObject().put("messageId", 1).put("conversationId", 7)
                    .put("senderId", 1).put("text", "Hello").put("createdAt", "2026-12-01T10:00:00Z");
            return response;
        });

        var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        int port = listener.getLocalPort();
        Duration timeout = Duration.ofSeconds(5);
        var group = new GroupService.Group(7, "Study", "2026-12-01", 2, 1, "owner", "MEMBER", false);
        var list = UserNavigator.createLoader(UserRoute.GROUPS.getFxmlPath());
        var settings = UserNavigator.createLoader(UserRoute.GROUP_SETTINGS.getFxmlPath());
        var chat = UserNavigator.createLoader(UserRoute.GROUP_CHAT.getFxmlPath());
        var session = UserSession.instance();
        try (var server = new ChatServer(listener, router)) {
            var serving = CompletableFuture.runAsync(() -> {
                try { server.serve(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            try {
                var wire = new ChatClient("127.0.0.1", port, timeout);
                onFxThread(() -> {
                    session.set(new AuthResult("test", 2, "bob", "Bob", "USER"));
                    session.attach(new HeartbeatTask(wire, "127.0.0.1", port, "test", timeout, 60));
                    list.load();
                    chat.load();
                    settings.load();
                    list.<GroupListController>getController().onShow();
                    var chatController = chat.<GroupChatController>getController();
                    chatController.setGroup(group);
                    chatController.onShow();
                    var settingsController = settings.<GroupSettingsController>getController();
                    settingsController.setGroup(group);
                    settingsController.onShow();
                });

                var groupRows = (TableView<?>) list.getNamespace().get("groupsTable");
                var members = (TableView<?>) settings.getNamespace().get("membersTable");
                var send = (Button) chat.getNamespace().get("sendButton");
                var message = (TextField) chat.getNamespace().get("messageField");
                var messages = (ListView<?>) chat.getNamespace().get("messagesList");
                var leave = (Button) settings.getNamespace().get("leaveButton");
                var promote = (Button) settings.getNamespace().get("promoteButton");
                var status = (Label) chat.getNamespace().get("statusLabel");
                BooleanSupplier membershipEnded = () ->
                        groupRows.getItems().isEmpty() && members.getItems().isEmpty()
                        && send.isDisabled() && message.isDisabled() && leave.isDisabled()
                        && messages.getItems().isEmpty() && status.getText().contains("không còn là thành viên");
                awaitFx(() -> groupRows.getItems().size() == 1 && members.getItems().size() == 2
                        && !send.isDisabled() && !leave.isDisabled() && promote.isDisabled()
                        && messages.getItems().size() == 1);

                var bound = peer.get(5, TimeUnit.SECONDS);
                var event = Protocol.object().put("conversationId", 7).put("userId", 2);
                for (String departure : List.of("REMOVE", "LEFT")) {
                    joined.set(false);
                    bound.send("GROUP_CHANGED", event.deepCopy().put("change", departure));
                    awaitFx(membershipEnded);

                    joined.set(true);
                    admin.set(true);
                    bound.send("GROUP_CHANGED", event.deepCopy().put("change", "ADD"));
                    awaitFx(() -> groupRows.getItems().size() == 1 && members.getItems().size() == 2
                            && !send.isDisabled() && !leave.isDisabled() && !promote.isDisabled()
                            && messages.getItems().size() == 1);
                }

                // If the event was missed offline, reconnect must still remove the group.
                joined.set(false);
                bound.disconnect();
                awaitFx(membershipEnded);
            } finally {
                onFxThread(() -> {
                    try {
                        if (list.getController() instanceof GroupListController controller) controller.close();
                        if (settings.getController() instanceof GroupSettingsController controller) controller.close();
                        if (chat.getController() instanceof GroupChatController controller) controller.close();
                    } finally {
                        session.clear();
                    }
                });
                server.close();
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static void awaitFx(BooleanSupplier condition) throws Exception {
        var satisfied = new AtomicReference<>(false);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            onFxThread(() -> satisfied.set(condition.getAsBoolean()));
            if (satisfied.get()) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        fail("Expected group UI state did not appear");
    }

    @Test
    void adminGroupScreensUseDefaultOrderAndFilterIcon() throws Exception {
        onFxThread(() -> {
            var loader = new FXMLLoader(AdminApp.class.getResource("/fxml/admin/group_list.fxml"));
            Parent root = loader.load();
            var order = (javafx.scene.control.ComboBox<?>) loader.getNamespace().get("sortDirectionFilter");
            assertNull(order.getValue());
            assertEquals("Mặc định", order.getPromptText());
            assertEquals(List.of("Tăng dần", "Giảm dần"), order.getItems());
            assertTrue(root.lookupAll(".button").stream().anyMatch(node ->
                node instanceof Button button && "Áp dụng".equals(button.getText())
                    && button.getGraphic() instanceof org.kordamp.ikonli.javafx.FontIcon icon
                    && "fas-filter".equals(icon.getIconLiteral())));
            assertNotNull(FXMLLoader.load(AdminApp.class.getResource("/fxml/admin/group_detail.fxml")));
        });
    }

    @Test
    void adminSpamScreensUseSchemaBackedControls() throws Exception {
        onFxThread(() -> {
            var list = new FXMLLoader(AdminApp.class.getResource("/fxml/admin/spam_reports.fxml"));
            Parent root = list.load();
            assertTrue(root.lookupAll(".button").stream().anyMatch(node ->
                node instanceof Button button && "Áp dụng".equals(button.getText())
                    && button.getGraphic() instanceof org.kordamp.ikonli.javafx.FontIcon icon
                    && "fas-filter".equals(icon.getIconLiteral())));
            var detail = new FXMLLoader(AdminApp.class.getResource("/fxml/admin/spam_report_detail.fxml"));
            detail.load();
            assertTrue(detail.getNamespace().containsKey("messageReferenceLabel"));
            assertTrue(detail.getNamespace().containsKey("reviewSummaryLabel"));
            assertFalse(detail.getNamespace().containsKey("evidenceList"));
            assertFalse(detail.getNamespace().containsKey("reporterMessageArea"));
        });
    }

    @Test
    void adminStatisticsScreensKeepFilterIconsAndRealDataColumns() throws Exception {
        onFxThread(() -> {
            for (String view : List.of("new_users", "friend_counts")) {
                var loader = new FXMLLoader(AdminApp.class.getResource("/fxml/admin/" + view + ".fxml"));
                Parent root = loader.load();
                assertTrue(root.lookupAll(".button").stream().anyMatch(node ->
                    node instanceof Button button && "Áp dụng".equals(button.getText())
                        && button.getGraphic() instanceof org.kordamp.ikonli.javafx.FontIcon icon
                        && "fas-filter".equals(icon.getIconLiteral())));
                assertFalse(loader.getNamespace().containsKey("activityColumn"));
            }
        });
    }

    private static void onFxThread(ThrowingRunnable action) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable exception) {
                result.completeExceptionally(exception);
            }
        });
        result.get(20, TimeUnit.SECONDS);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
