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
import com.chatapp.user.controller.GroupListController;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.FriendRequestService.Incoming;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
                 UserRoute.REGISTER,
                 UserRoute.FORGOT_PASSWORD,
                 UserRoute.FORGOT_PASSWORD_OTP,
                 UserRoute.FORGOT_SUCCESS,
                 UserRoute.FORGOT_FAIL,
                 UserRoute.CHAT,
                 UserRoute.FRIENDS,
                 UserRoute.FRIEND_REQUESTS,
                 UserRoute.SEARCH_USERS,
                 UserRoute.GROUPS,
                 UserRoute.CREATE_GROUP,
                 UserRoute.PROFILE,
                UserRoute.CHANGE_PASSWORD
            )) {
                var loader = UserNavigator.createLoader(route.getFxmlPath());
                Parent page = loader.load();
                assertNotNull(page, "FXML failed: " + route.getFxmlPath());
                if (route == UserRoute.PROFILE) {
                    assertFalse(loader.getNamespace().containsKey("privacyCard"));
                    assertFalse(loader.getNamespace().containsKey("privacyTitle"));
                    var date = (DatePicker) loader.getNamespace().get("birthDateInput");
                    var birthday = java.time.LocalDate.of(2002, 9, 5);
                    assertEquals("05/09/2002", date.getConverter().toString(birthday));
                    assertEquals(birthday, date.getConverter().fromString("05/09/2002"));
                }
            }
        });
    }

    @Test
    void toolsSearchSubmitsWithEnterAndFiltersAndSortsAcrossPages() throws Exception {
        var firstSearch = new CompletableFuture<JsonNode>();
        var nextSearch = new CompletableFuture<JsonNode>();
        var router = new MessageRouter();
        com.chatapp.server.PublicTestHandlers.register(router, "HEARTBEAT", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_LIST", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("conversations").addObject()
                    .put("conversationId", 7).put("peerId", 23).put("username", "bob");
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "GROUP_LIST", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("groups").addObject().put("conversationId", 8).put("groupName", "Study")
                    .put("createdAt", "2026-12-01T00:00:00Z").put("memberCount", 2)
                    .put("creatorId", 2).put("creatorUsername", "alice").put("role", "ADMIN").put("encrypted", false);
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "GROUP_MEMBERS", (payload, events) -> {
            assertEquals(8, payload.path("conversationId").asLong());
            var response = Protocol.object();
            response.putArray("members").addObject().put("userId", 2).put("username", "alice")
                    .put("fullName", "Alice").put("role", "ADMIN").put("online", true)
                    .put("joinedAt", "2026-12-01T00:00:00Z");
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_HISTORY", (payload, events) -> {
            assertEquals(8, payload.path("conversationId").asLong());
            var response = Protocol.object();
            response.putArray("messages").addObject().put("messageId", 4).put("conversationId", 8)
                    .put("senderId", 2).put("text", " needle out of range").put("createdAt", "2026-12-03T10:00:00Z");
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_SEARCH", (payload, events) -> {
            var response = Protocol.object();
            var rows = response.putArray("messages");
            if (payload.has("beforeMessageId")) {
                nextSearch.complete(payload);
                rows.addObject().put("messageId", 1).put("conversationId", 7).put("senderId", 2)
                        .put("text", " needle older").put("createdAt", "2026-12-01T10:00:00Z");
            } else {
                firstSearch.complete(payload);
                rows.addObject().put("messageId", 4).put("conversationId", 8).put("senderId", 2)
                        .put("text", " needle out of range").put("createdAt", "2026-12-03T10:00:00Z");
                rows.addObject().put("messageId", 3).put("conversationId", 7).put("senderId", 23)
                        .put("text", " needle peer").put("createdAt", "2026-12-02T10:00:00Z");
                rows.addObject().put("messageId", 2).put("conversationId", 7).put("senderId", 2)
                        .put("text", " needle newer").put("createdAt", "2026-12-02T10:00:00Z");
            }
            return response;
        });

        var stage = new AtomicReference<Stage>();
        var session = UserSession.instance();
        var loader = UserNavigator.createLoader(UserRoute.MAIN_LAYOUT.getFxmlPath());
        Duration timeout = Duration.ofSeconds(5);
        var listener = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        try (var server = new ChatServer(listener, router)) {
            int port = listener.getLocalPort();
            var serving = CompletableFuture.runAsync(() -> {
                try { server.serve(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            try {
                var wire = new ChatClient("127.0.0.1", port, timeout);
                onFxThread(() -> {
                    session.set(new AuthResult("test", 2, "alice", "Alice", "USER"));
                    session.attach(new HeartbeatTask(wire, "127.0.0.1", port, "test", timeout, 60));
                    var owner = new Stage();
                    stage.set(owner);
                    owner.setScene(new Scene(loader.load(), 1100, 720));
                    owner.show();
                    ((Button) owner.getScene().lookup("#friendsNav")).fire();
                });
                var owner = stage.get();
                onFxThread(() -> {
                    var menu = (MenuButton) owner.getScene().lookup("#toolsNav");
                    assertTrue(menu.getItems().stream().noneMatch(item -> "Bạn bè đang online".equals(item.getText())));
                    var search = menu.getItems().stream()
                            .filter(item -> "Tìm tin nhắn".equals(item.getText())).findFirst().orElseThrow();
                    interactWithDialog(owner, search::fire, pane -> {
                        assertNull(owner.getScene().lookup("#searchInput"));
                        var input = (TextField) pane.getContent();
                        input.setText(" needle ");
                        input.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                                false, false, false, false));
                    });
                    assertEquals(" needle ", ((TextField) owner.getScene().lookup("#searchInput")).getText());
                    assertNull(owner.getScene().lookup("#searchAll"));
                });
                var request = firstSearch.get(5, TimeUnit.SECONDS);
                assertEquals(" needle ", request.path("term").asText());
                assertFalse(request.has("conversationId"));
                awaitFx(() -> searchResultIds(owner).equals(List.of(4L, 3L, 2L)));

                onFxThread(() -> {
                    interactWithDialog(owner, ((Button) owner.getScene().lookup("#searchFilterButton"))::fire, pane -> {
                        var fields = (GridPane) pane.getContent();
                        var senders = (ComboBox<?>) fields.getChildren().get(1);
                        assertTrue(senders.getItems().contains("alice"));
                        senders.getSelectionModel().select(senders.getItems().indexOf("alice"));
                        var end = OffsetDateTime.parse("2026-12-02T10:00:00Z")
                                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
                        ((DatePicker) fields.getChildren().get(3)).setValue(end.minusDays(1));
                        ((DatePicker) fields.getChildren().get(5)).setValue(end);
                        pressDialogButton(pane, "Áp dụng");
                    });
                    assertEquals(List.of(2L), searchResultIds(owner));
                    ((Button) owner.getScene().lookup("#searchMore")).fire();
                });
                assertEquals(2L, nextSearch.get(5, TimeUnit.SECONDS).path("beforeMessageId").asLong());
                awaitFx(() -> searchResultIds(owner).equals(List.of(2L, 1L)));
                onFxThread(() -> {
                    interactWithDialog(owner, ((Button) owner.getScene().lookup("#searchSortButton"))::fire, pane -> {
                        var order = (ComboBox<?>) pane.getContent().lookup(".combo-box");
                        order.getSelectionModel().selectLast();
                        ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    });
                    assertEquals(List.of(1L, 2L), searchResultIds(owner));
                    interactWithDialog(owner, ((Button) owner.getScene().lookup("#searchFilterButton"))::fire,
                            pane -> pressDialogButton(pane, "Xóa bộ lọc"));
                    assertEquals(List.of(1L, 2L, 3L, 4L), searchResultIds(owner));
                    ((ListView<?>) owner.getScene().lookup("#searchResults")).getSelectionModel().selectLast();
                    ((Button) owner.getScene().lookup("#openSearchResultButton")).fire();
                });
                awaitFx(() -> ((ListView<?>) owner.getScene().lookup("#messageList"))
                        .getSelectionModel().getSelectedItem() instanceof ChatMessageView selected
                        && selected.conversationId() == 8 && selected.messageId() == 4L);
            } finally {
                onFxThread(() -> {
                    if (stage.get() != null) stage.get().close();
                    session.clear();
                });
                server.close();
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static List<Long> searchResultIds(Stage owner) {
        var results = (ListView<?>) owner.getScene().lookup("#searchResults");
        return results.getItems().stream().map(ChatMessageView.class::cast).map(ChatMessageView::messageId).toList();
    }

    private static void interactWithDialog(Stage owner, Runnable open, Consumer<DialogPane> interact) {
        var result = new CompletableFuture<Void>();
        Platform.runLater(() -> {
            Stage popup = null;
            try {
                popup = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                assertNotEquals(Modality.NONE, popup.getModality());
                var pane = (DialogPane) popup.getScene().getRoot();
                pane.applyCss();
                var primary = pane.getButtonTypes().stream().map(pane::lookupButton)
                        .filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(Button::isDefaultButton).findFirst().orElseThrow();
                var primaryColor = primary.getStyleClass().contains("portal-danger") ? "#B42318" : "#FF7700";
                assertEquals(Color.web(primaryColor), primary.getBackground().getFills().getFirst().getFill());
                interact.accept(pane);
                assertFalse(popup.isShowing());
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            } finally {
                if (popup != null && popup.isShowing()) popup.close();
            }
        });
        open.run();
        assertTrue(result.isDone(), "Expected the dialog to block until closed");
        result.join();
    }

    private static void pressDialogButton(DialogPane pane, String label) {
        var type = pane.getButtonTypes().stream().filter(button -> label.equals(button.getText())).findFirst().orElseThrow();
        ((Button) pane.lookupButton(type)).fire();
    }

    @Test
    void chatOpensPeerProfileAndSpamReportBeforeBlockingPeer() throws Exception {
        var requestedFriend = new CompletableFuture<Long>();
        var submittedReport = new CompletableFuture<JsonNode>();
        var blockedPeer = new CompletableFuture<Long>();
        var router = new MessageRouter();
        com.chatapp.server.PublicTestHandlers.register(router, "HEARTBEAT", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "AUTH_RESUME", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_LIST", (payload, events) -> {
            var response = Protocol.object();
            var conversations = response.putArray("conversations");
            if (!blockedPeer.isDone()) {
                conversations.addObject().put("conversationId", 7).put("peerId", 23).put("username", "bob");
            }
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_HISTORY", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("messages").addObject().put("messageId", 1).put("conversationId", 7)
                    .put("senderId", 2).put("text", "Tin nhắn của tôi").put("createdAt", "2026-12-01T10:00:00Z");
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "FRIEND_PROFILE_GET", (payload, events) -> {
            requestedFriend.complete(payload.path("friendId").asLong());
            return Protocol.object().put("username", "bob").put("fullName", "Bob")
                    .put("email", "bob@example.test").put("gender", "OTHER").put("birthDate", "2002-09-05");
        });
        com.chatapp.server.PublicTestHandlers.register(router, "REPORT_CREATE", (payload, events) -> {
            submittedReport.complete(payload);
            return Protocol.object().put("reportId", 42);
        });
        com.chatapp.server.PublicTestHandlers.register(router, "BLOCK_ADD", (payload, events) -> {
            blockedPeer.complete(payload.path("userId").asLong());
            return Protocol.object().put("blocked", true);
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
                var blockButton = (Button) loader.getNamespace().get("blockUserButton");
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
                awaitFx(() -> owner.get().getScene().getRoot().lookupAll(".chat-bubble-out").stream()
                        .anyMatch(node -> node instanceof Label bubble && "Tin nhắn của tôi".equals(bubble.getText())));
                awaitFx(() -> popup.get().getScene().lookup("#displayNameLabel") instanceof Label name
                        && "Bob".equals(name.getText()));
                onFxThread(() -> {
                    assertFalse(popup.get().getScene().lookup("#profileNavigation").isVisible());
                    assertFalse(popup.get().getScene().lookup("#profileEditActions").isVisible());
                    assertEquals("Khác", ((Label) popup.get().getScene().lookup("#genderLabel")).getText());
                    assertEquals("05/09/2002", ((Label) popup.get().getScene().lookup("#birthDateLabel")).getText());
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

                    var header = reportButton.getParent().getChildrenUnmodifiable();
                    assertSame(blockButton, header.get(header.indexOf(reportButton) + 1));
                    interactWithDialog(owner.get(), blockButton::fire, pane -> {
                        var confirm = (Button) pane.lookupButton(ButtonType.OK);
                        assertTrue(confirm.getStyleClass().contains("portal-danger"));
                        confirm.fire();
                    });
                });
                assertEquals(23L, blockedPeer.get(5, TimeUnit.SECONDS));
                var status = (Label) loader.getNamespace().get("conversationStatus");
                awaitFx(() -> status.getText().equals("Đã chặn @bob."));
                onFxThread(() -> {
                    assertTrue(conversations.getItems().isEmpty());
                    assertTrue(composer.isDisabled());
                    assertTrue(blockButton.isDisabled());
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
    void unifiedChatLoadsGroupsAndRefreshesMembershipActions() throws Exception {
        var joined = new AtomicBoolean(true);
        var admin = new AtomicBoolean(false);
        var newMember = new AtomicBoolean(false);
        var peer = new CompletableFuture<MessageRouter.Events>();
        var submittedReport = new CompletableFuture<JsonNode>();
        var router = new MessageRouter();
        com.chatapp.server.PublicTestHandlers.register(router, "HEARTBEAT", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "AUTH_RESUME", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_LIST", (payload, events) -> {
            var response = Protocol.object();
            response.putArray("conversations").addObject()
                    .put("conversationId", 9).put("peerId", 4).put("username", "direct");
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "GROUP_LIST", (payload, events) -> {
            peer.complete(events);
            var response = Protocol.object();
            var groups = response.putArray("groups");
            if (joined.get()) {
                groups.addObject().put("conversationId", 7).put("groupName", "Study")
                        .put("createdAt", "2026-12-01").put("memberCount", 3).put("creatorId", 1)
                        .put("creatorUsername", "owner").put("role", admin.get() ? "ADMIN" : "MEMBER")
                        .put("encrypted", false);
            }
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "GROUP_MEMBERS", (payload, events) -> {
            if (!joined.get()) throw new Protocol.Failure("FORBIDDEN", "Membership ended");
            var response = Protocol.object();
            var members = response.putArray("members");
            members.addObject().put("userId", 1).put("username", "owner").put("fullName", "Owner")
                    .put("role", "ADMIN").put("joinedAt", "2026-12-01").put("online", true);
            members.addObject().put("userId", 2).put("username", "bob").put("fullName", "Bob")
                    .put("role", admin.get() ? "ADMIN" : "MEMBER").put("joinedAt", "2026-12-01").put("online", true);
            members.addObject().put("userId", 3).put("username", "eve").put("fullName", "Eve")
                    .put("role", "MEMBER").put("joinedAt", "2026-12-01").put("online", false);
            if (newMember.get()) {
                members.addObject().put("userId", 6).put("username", "dana").put("fullName", "Dana")
                        .put("role", "MEMBER").put("joinedAt", "2026-12-01").put("online", true);
            }
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_HISTORY", (payload, events) -> {
            var response = Protocol.object();
            var messages = response.putArray("messages");
            if (payload.path("conversationId").asLong() == 7) {
                long before = payload.path("beforeMessageId").asLong();
                if (before == 0) {
                    messages.addObject().put("messageId", 39).put("conversationId", 7)
                            .put("senderId", 5).put("senderUsername", "former").put("text", "Hello")
                            .put("createdAt", "2026-12-01T10:00:00Z");
                    messages.addObject().put("messageId", 40).put("conversationId", 7)
                            .put("senderId", 1).put("text", "Hello from the owner")
                            .put("createdAt", "2026-12-01T10:05:00Z");
                } else if (before == 39) {
                    messages.addObject().put("messageId", 10).put("conversationId", 7)
                            .put("senderId", 3).put("text", "A hidden NEEDLE")
                            .put("createdAt", "2026-12-01T09:00:00Z");
                }
            }
            return response;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "REPORT_CREATE", (payload, events) -> {
            submittedReport.complete(payload);
            return Protocol.object().put("reportId", 42);
        });

        var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        int port = listener.getLocalPort();
        Duration timeout = Duration.ofSeconds(5);
        var list = UserNavigator.createLoader(UserRoute.GROUPS.getFxmlPath());
        var chat = UserNavigator.createLoader(UserRoute.CHAT.getFxmlPath());
        var stage = new AtomicReference<Stage>();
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
                    var window = new Stage();
                    stage.set(window);
                    window.setScene(new Scene(chat.load(), 1100, 720));
                    window.show();
                    list.<GroupListController>getController().onShow();
                });

                var groupRows = (TableView<?>) list.getNamespace().get("groupsTable");
                var conversations = (ListView<?>) chat.getNamespace().get("conversationList");
                var tools = (TabPane) chat.getNamespace().get("conversationTools");
                var membersTab = (Tab) chat.getNamespace().get("membersTab");
                var searchTab = (Tab) chat.getNamespace().get("searchTab");
                var members = (TableView<?>) membersTab.getContent().lookup("#membersTable");
                var send = (Button) chat.getNamespace().get("sendButton");
                var message = (TextField) chat.getNamespace().get("messageInput");
                var messages = (ListView<?>) chat.getNamespace().get("messageList");
                var leave = (Button) membersTab.getContent().lookup("#leaveButton");
                var promote = (Button) membersTab.getContent().lookup("#promoteButton");
                var results = (ListView<?>) chat.getNamespace().get("searchResults");
                var status = (Label) chat.getNamespace().get("conversationStatus");
                BooleanSupplier membershipEnded = () ->
                        groupRows.getItems().isEmpty() && conversations.getItems().size() == 1 && members.getItems().isEmpty()
                        && send.isDisabled() && message.isDisabled() && leave.isDisabled()
                        && messages.getItems().isEmpty() && status.getText().contains("không còn là thành viên");
                awaitFx(() -> conversations.getItems().size() == 2);
                onFxThread(() -> {
                    assertEquals("Study · Nhóm", conversations.getItems().getFirst().toString());
                    assertEquals("@direct", conversations.getItems().getLast().toString());
                    conversations.getSelectionModel().selectFirst();
                });
                awaitFx(() -> groupRows.getItems().size() == 1 && members.getItems().size() == 3
                        && !send.isDisabled() && !leave.isDisabled() && messages.getItems().size() == 2);
                awaitFx(() -> messages.lookupAll(".chat-sender").stream()
                        .filter(node -> node instanceof Label label && label.isVisible())
                        .map(node -> ((Label) node).getText()).toList().containsAll(List.of("@former", "@owner")));
                onFxThread(() -> {
                    assertEquals(membersTab, tools.getSelectionModel().getSelectedItem());
                    tools.getSelectionModel().select(searchTab);
                    assertFalse(chat.getNamespace().containsKey("searchAll"));
                    ((TextField) chat.getNamespace().get("searchInput")).setText("needle");
                    ((Button) chat.getNamespace().get("searchButton")).fire();
                });
                awaitFx(() -> results.getItems().size() == 1);
                onFxThread(() -> {
                    assertEquals(10L, ((ChatMessageView) results.getItems().getFirst()).messageId());
                    assertEquals(2, messages.getItems().size());
                    results.getSelectionModel().selectFirst();
                    ((Button) chat.getNamespace().get("openSearchResultButton")).fire();
                });
                awaitFx(() -> messages.getSelectionModel().getSelectedItem() instanceof ChatMessageView selected
                        && selected.messageId() == 10L);
                onFxThread(() -> {
                    tools.getSelectionModel().select(membersTab);
                    assertEquals(1, results.getItems().size());
                    members.getSelectionModel().select(2);
                    assertTrue(promote.isDisabled());
                    ((Button) chat.getNamespace().get("reportSpamButton")).fire();
                    var reportWindow = Window.getWindows().stream()
                            .filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(window -> window.getOwner() == stage.get()).findFirst().orElseThrow();
                    var form = reportWindow.getScene();
                    var usernames = (ComboBox<?>) form.lookup("#reportedUsernameComboBox");
                    assertTrue(usernames.isVisible());
                    assertEquals(List.of("owner", "eve"), usernames.getItems());
                    assertNull(usernames.getValue());
                    usernames.getSelectionModel().select(1);
                    ((Button) form.lookup("#submitButton")).fire();
                    reportWindow.close();
                });
                assertEquals("eve", submittedReport.get(5, TimeUnit.SECONDS).path("reportedUsername").asText());

                var bound = peer.get(5, TimeUnit.SECONDS);
                newMember.set(true);
                bound.send("CHAT_MESSAGE", Protocol.object().put("messageId", 41).put("conversationId", 7)
                        .put("senderId", 6).put("text", "Hello from a new member")
                        .put("createdAt", "2026-12-01T10:06:00Z"));
                awaitFx(() -> messages.lookupAll(".chat-sender").stream()
                        .anyMatch(node -> node instanceof Label name && name.isVisible() && "@dana".equals(name.getText())));
                newMember.set(false);

                onFxThread(() -> {
                    conversations.getSelectionModel().selectLast();
                    assertEquals(List.of(searchTab), tools.getTabs());
                    assertTrue(results.getItems().isEmpty());
                    assertEquals("@direct", ((Label) chat.getNamespace().get("peerName")).getText());
                    assertTrue(messages.getItems().isEmpty());
                    conversations.getSelectionModel().selectFirst();
                });
                awaitFx(() -> !send.isDisabled() && messages.getItems().size() == 2);

                var event = Protocol.object().put("conversationId", 7).put("userId", 2);
                for (String departure : List.of("REMOVE", "LEFT")) {
                    joined.set(false);
                    bound.send("GROUP_CHANGED", event.deepCopy().put("change", departure));
                    awaitFx(membershipEnded);

                    joined.set(true);
                    admin.set(true);
                    bound.send("GROUP_CHANGED", event.deepCopy().put("change", "ADD"));
                    awaitFx(() -> groupRows.getItems().size() == 1 && conversations.getItems().size() == 2
                            && members.getItems().size() == 3 && !send.isDisabled() && !leave.isDisabled()
                            && messages.getItems().size() == 2);
                    onFxThread(() -> {
                        members.getSelectionModel().select(2);
                        assertFalse(promote.isDisabled());
                    });
                }

                // If the event was missed offline, reconnect must still remove the group.
                joined.set(false);
                bound.disconnect();
                awaitFx(membershipEnded);
            } finally {
                onFxThread(() -> {
                    try {
                        if (list.getController() instanceof GroupListController controller) controller.close();
                        if (chat.getController() instanceof ChatController controller) controller.close();
                        if (stage.get() != null) stage.get().close();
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
    void llmConfigurationModalSavesServerSettings(@TempDir Path directory) throws Exception {
        var path = Files.createFile(directory.resolve("server.local.properties"));
        var file = new LlmSettingsFile(path);
        onFxThread(() -> {
            var dialog = LlmConfigDialog.createDialog(file, file.read(), null, null);
            dialog.show();
            try {
                assertEquals(Modality.APPLICATION_MODAL, dialog.getModality());
                var pane = dialog.getDialogPane();
                ((CheckBox) pane.lookup("#llmEnabled")).setSelected(true);
                var save = pane.getButtonTypes().getFirst();
                ((Button) pane.lookupButton(save)).fire();
                assertTrue(dialog.isShowing(), "Missing key must keep the modal open");
                ((javafx.scene.control.PasswordField) pane.lookup("#llmApiKey")).setText("test-key");
                ((Button) pane.lookupButton(save)).fire();
                assertFalse(dialog.isShowing());
            } finally {
                dialog.close();
            }
        });
        assertEquals("gpt-5.4-mini", file.read().getProperty("llm.model"));
        assertEquals("test-key", file.read().getProperty("llm.api.key"));
    }

    @Test
    void chatAiMentionUsesTenRecentMessagesAndSendsOnlyTheChosenSuggestion() throws Exception {
        var requests = new LinkedBlockingQueue<JsonNode>();
        var sent = new CompletableFuture<JsonNode>();
        var router = new MessageRouter();
        com.chatapp.server.PublicTestHandlers.register(router, "HEARTBEAT", (payload, events) -> Protocol.object());
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_HISTORY", (payload, events) -> {
            var result = Protocol.object();
            var messages = result.putArray("messages");
            int limit = payload.path("limit").asInt();
            for (int id = Math.max(1, 13 - limit); id <= 12; id++) {
                messages.addObject().put("messageId", id).put("conversationId", 7).put("senderId", id == 12 ? 2 : 23)
                        .put("text", "Tin " + id).put("createdAt", "2026-12-01T10:%02d:00Z".formatted(id));
            }
            return result;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "LLM_SUGGEST", (payload, events) -> {
            requests.add(payload);
            var result = Protocol.object();
            result.putArray("options").add("Phương án A").add("Phương án B").add("Phương án C");
            return result;
        });
        com.chatapp.server.PublicTestHandlers.register(router, "CHAT_SEND", (payload, events) -> {
            sent.complete(payload);
            return Protocol.object().put("messageId", 13).put("createdAt", "2026-12-01T10:13:00Z");
        });
        var loader = UserNavigator.createLoader(UserRoute.CHAT.getFxmlPath());
        var session = UserSession.instance();
        var owner = new AtomicReference<Stage>();
        var timeout = Duration.ofSeconds(5);
        try (var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
             var server = new ChatServer(listener, router);
             var wire = new ChatClient("127.0.0.1", listener.getLocalPort(), timeout)) {
            var serving = CompletableFuture.runAsync(() -> {
                try { server.serve(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            try {
                onFxThread(() -> {
                    session.set(new AuthResult("test", 2, "alice", "Alice", "USER"));
                    session.attach(new HeartbeatTask(wire, "127.0.0.1", listener.getLocalPort(), "test", timeout, 60));
                    var stage = new Stage();
                    owner.set(stage);
                    stage.setScene(new Scene(loader.load(), 1100, 720));
                    stage.show();
                    loader.<ChatController>getController().openConversation(7);
                });
                var composer = (TextField) loader.getNamespace().get("messageInput");
                var options = (javafx.scene.layout.VBox) loader.getNamespace().get("aiOptions");
                awaitFx(() -> !composer.isDisabled());
                onFxThread(() -> {
                    composer.requestFocus();
                    composer.appendText("@");
                    composer.appendText("A");
                    composer.appendText("I");
                    composer.appendText("Chỉnh bản nháp");
                    var mention = (Label) loader.getNamespace().get("aiMention");
                    assertTrue(mention.isVisible());
                    assertEquals("@AI", mention.getText());
                    owner.get().getScene().getRoot().applyCss();
                    assertEquals(javafx.scene.paint.Color.web("#FF7700"), mention.getTextFill());
                    assertTrue(mention.getFont().getStyle().contains("Bold"));
                    assertEquals("Chỉnh bản nháp", composer.getText());
                    composer.fireEvent(new javafx.event.ActionEvent());
                });
                var first = requests.poll(5, TimeUnit.SECONDS);
                assertNotNull(first);
                assertEquals("Chỉnh bản nháp", first.path("input").asText());
                assertEquals(10, first.path("context").size());
                assertEquals("Tin 3", first.at("/context/0/text").asText());
                assertEquals("Tin 12", first.at("/context/9/text").asText());
                assertTrue(first.at("/context/9/mine").asBoolean());
                awaitFx(() -> options.getChildren().size() == 3);
                onFxThread(() -> {
                    assertFalse(sent.isDone());
                    ((Button) loader.getNamespace().get("rejectAiButton")).fire();
                    assertEquals("Chỉnh bản nháp", composer.getText());
                    assertTrue(options.getChildren().isEmpty());
                    assertFalse(sent.isDone());
                    composer.fireEvent(new javafx.event.ActionEvent());
                });
                assertNotNull(requests.poll(5, TimeUnit.SECONDS));
                awaitFx(() -> options.getChildren().size() == 3);
                onFxThread(() -> ((Button) options.getChildren().get(1)).fire());
                assertEquals("Phương án B", sent.get(5, TimeUnit.SECONDS).path("text").asText());
                onFxThread(() -> {
                    assertTrue(composer.getText().isEmpty());
                    assertFalse(((Label) loader.getNamespace().get("aiMention")).isVisible());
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
