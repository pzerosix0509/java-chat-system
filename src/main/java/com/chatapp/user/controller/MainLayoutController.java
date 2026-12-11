package com.chatapp.user.controller;

import java.util.ArrayList;
import java.util.List;
import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.auth.ChatClientAuthGateway;
import com.chatapp.user.component.UserDialogs;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.stage.Modality;
import javafx.stage.Stage;

/** Authenticated shell: shared content host, navigation entries and logout. */
public class MainLayoutController {

    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");

    @FXML
    private StackPane contentHost;

    @FXML
    private Label statusLabel;

    @FXML private ButtonBase chatNav;
    @FXML private ButtonBase friendsNav;
    @FXML private ButtonBase groupsNav;
    @FXML private ButtonBase toolsNav;
    @FXML private ButtonBase accountNav;

    private final UserSession session = UserSession.instance();

    private ChatClientAuthGateway gateway;
    private Consumer<Optional<AuthResult>> sessionListener;
    private UserRoute currentRoute;
    private boolean groupMode;
    private boolean loggingOut;
    private ChatController chat;
    private boolean detached;
    private final List<AutoCloseable> subscriptions = new ArrayList<>();
    private AutoCloseable pageLifecycle;

    @FXML
    private void initialize() {
        statusLabel.visibleProperty().bind(statusLabel.textProperty().isNotEmpty());
        statusLabel.managedProperty().bind(statusLabel.visibleProperty());
        gateway = new ChatClientAuthGateway();
        sessionListener = value -> {
            if (value.isEmpty()) {
                detach();
                showLogin();
            }
        };
        session.addListener(sessionListener);
        contentHost.sceneProperty().addListener((prop, oldScene, scene) -> {
            if (scene != null) scene.windowProperty().addListener((window, old, next) -> {
                if (old != null && next == null) detach();
            });
        });
        var transport = session.transport();
        if (transport != null) {
            subscriptions.add(transport.observe(state -> Platform.runLater(() -> {
                if (detached || loggingOut || session.transport() != transport) return;
                statusLabel.setText(state.message());
                switch (state) {
                    case ONLINE -> { }
                    case RECONNECTING -> { }
                    default -> {
                        Stage stage = (Stage) statusLabel.getScene().getWindow();
                        session.clear();
                        Label notice = (Label) stage.getScene().lookup("#errorLabel");
                        notice.setText(state.message());
                        notice.setVisible(true);
                        notice.setManaged(true);
                    }
                }
            })));
        }
        showRoute(groupMode ? UserRoute.GROUPS : UserRoute.CHAT);
    }

    public void setGroupMode(boolean groupMode) {
        this.groupMode = groupMode;
        showRoute(groupMode ? UserRoute.GROUPS : UserRoute.CHAT);
    }

    @FXML
    private void handleChat() {
        showRoute(UserRoute.CHAT);
    }

    @FXML
    private void handleFriends() {
        showRoute(UserRoute.FRIENDS);
    }

    @FXML
    private void handleGroups() {
        showRoute(UserRoute.GROUPS);
    }

    @FXML
    private void handleSearchUsers() {
        showRoute(UserRoute.SEARCH_USERS);
    }

    @FXML
    private void handleBlockedUsers() {
        showRoute(UserRoute.BLOCKED_USERS);
    }

    @FXML
    private void handleFriendRequests() {
        showRoute(UserRoute.FRIEND_REQUESTS);
    }

    @FXML
    private void handleTools() {
        var dialog = new Dialog<String>();
        dialog.initOwner(contentHost.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Tìm tin nhắn");
        var term = new TextField();
        term.setPromptText("Nhập nội dung tin nhắn");
        term.setAccessibleText("Nội dung tin nhắn");
        var submit = new ButtonType("Tìm kiếm", ButtonData.OK_DONE);
        var pane = dialog.getDialogPane();
        pane.setContent(term);
        pane.getButtonTypes().addAll(submit, new ButtonType("Hủy", ButtonData.CANCEL_CLOSE));
        UserDialogs.style(dialog);
        var button = (Button) pane.lookupButton(submit);
        button.disableProperty().bind(term.textProperty().map(text -> !ChatController.validSearchTerm(text)));
        term.setOnAction(event -> {
            button.fire();
            event.consume();
        });
        dialog.setOnShown(event -> Platform.runLater(term::requestFocus));
        dialog.setResultConverter(choice -> choice == submit ? term.getText() : null);
        dialog.showAndWait().ifPresent(text -> {
            if (detached) return;
            showRoute(UserRoute.CHAT);
            if (chat != null) chat.searchDirectMessages(text);
        });
    }

    @FXML
    private void handleLlmAssist() {
        if (chat == null || !chat.openLlmAssist()) showRoute(UserRoute.LLM_ASSIST);
    }

    @FXML
    private void handleSpamReport() {
        showRoute(UserRoute.SPAM_REPORT);
    }

    @FXML
    private void handleProfile() {
        showRoute(UserRoute.PROFILE);
    }

    @FXML
    private void handleChangePassword() {
        showRoute(UserRoute.CHANGE_PASSWORD);
    }

    @FXML
    private void handleLogout() {
        if (loggingOut) return;
        loggingOut = true;
        String token = session.current()
            .map(AuthResult::sessionToken)
            .orElse("");

        CompletableFuture<Void> logout = token.isBlank()
            ? CompletableFuture.completedFuture(null)
            : gateway.logout(token, session.transport());

        logout.whenComplete((ignored, error) -> Platform.runLater(() -> {
            loggingOut = false;
            if (error != null) {
                statusLabel.setText(AuthFailure.message(error));
                return;
            }
            detach();
            session.clear();
            showLogin();
        }));
    }

    private void openDirect(long userId) {
        var transport = session.transport();
        if (transport == null) return;
        new com.chatapp.user.service.ChatService(transport).open(userId).whenComplete((id, error) -> Platform.runLater(() -> {
            if (detached || session.transport() != transport) return;
            if (error != null) statusLabel.setText(AuthFailure.message(error));
            else showRoute(UserRoute.CHAT, id);
        }));
    }

    private void showRoute(UserRoute route) {
        showRoute(route, null);
    }

    private void navigateRoute(UserRoute route) {
        showRoute(route, null);
    }

    private void showRoute(UserRoute route, Object context) {
        if (route == currentRoute) {
            if (route == UserRoute.CHAT && chat != null) {
                if (context instanceof Long id) chat.openConversation(id);
                if (context instanceof GroupService.Group group) chat.openGroup(group);
                return;
            }
            if (context == null) return;
        }
        try {
            if (pageLifecycle != null) {
                try { pageLifecycle.close(); } catch (Exception ignored) { }
                pageLifecycle = null;
            }
            FXMLLoader loader = UserNavigator.createLoader(route.getFxmlPath());
            Parent page = loader.load();
            chat = loader.getController() instanceof ChatController controller ? controller : null;
            if (chat != null) {
                chat.navigateWithinShell(this::navigateRoute);
                if (context instanceof Long id) chat.openConversation(id);
                if (context instanceof GroupService.Group group) chat.openGroup(group);
            }
            contentHost.getChildren().setAll(page);
            if (currentRoute != null) {
                navFor(currentRoute).pseudoClassStateChanged(CURRENT, false);
            }
            currentRoute = route;
            navFor(route).pseudoClassStateChanged(CURRENT, true);
            statusLabel.setText("");
            if (loader.getController() instanceof ProfileController profileController) {
                profileController.onShow(() -> showRoute(
                        groupMode ? UserRoute.GROUPS : UserRoute.CHAT
                ));
            }
            if (loader.getController() instanceof SearchUsersController searchUsersController) {
                searchUsersController.setOpenChat(this::openDirect);
                searchUsersController.setCreateGroup(username -> showRoute(UserRoute.CREATE_GROUP, username));
                searchUsersController.onShow();
            }
            if (loader.getController() instanceof FriendsController friendsController) {
                friendsController.setOpenChat(this::openDirect);
                friendsController.setCreateGroup(username -> showRoute(UserRoute.CREATE_GROUP, username));
                friendsController.onShow();
            }
            if (loader.getController() instanceof GroupListController groupListController) {
                groupListController.setNavigation(this::navigateRoute);
                groupListController.setOpenChat(group -> showRoute(UserRoute.CHAT, group));
                groupListController.onShow();
            }
            if (loader.getController() instanceof CreateGroupController createGroupController) {
                createGroupController.setNavigation(this::navigateRoute);
                if (context instanceof String username) createGroupController.setInitialMember(username);
                createGroupController.onShow();
            }
            if (loader.getController() instanceof AutoCloseable closeable) pageLifecycle = closeable;
            if (loader.getController() instanceof FriendRequestsController friendRequestsController) {
                friendRequestsController.onShow();
            }
            if (loader.getController() instanceof BlockedUsersController blockedUsersController) {
                blockedUsersController.onShow();
            }
            if (loader.getController() instanceof SpamReportController spamReportController) {
                spamReportController.onShow();
            }
            if (loader.getController() instanceof LlmAssistController llmAssistController) {
                llmAssistController.onShow();
            }
        } catch (IOException exception) {
            statusLabel.setText("Không thể mở màn hình: " + exception.getMessage());
        }
    }

    private ButtonBase navFor(UserRoute route) {
        return switch (route) {
            case CHAT -> chatNav;
            case FRIENDS -> friendsNav;
            case GROUPS, CREATE_GROUP -> groupsNav;
            case PROFILE, CHANGE_PASSWORD -> accountNav;
            default -> toolsNav;
        };
    }

    private void detach() {
        if (detached) return;
        detached = true;
        for (var subscription : subscriptions) {
            try { subscription.close(); } catch (Exception ignored) { /* Listener removal only. */ }
        }
        subscriptions.clear();
        if (chat != null) chat.close();
        if (pageLifecycle != null) {
            try { pageLifecycle.close(); } catch (Exception ignored) { }
            pageLifecycle = null;
        }
        if (sessionListener != null) {
            session.removeListener(sessionListener);
            sessionListener = null;
        }
        gateway.close();
    }

    private void showLogin() {
        try {
            Stage stage = (Stage) contentHost.getScene().getWindow();
            UserNavigator.show(stage, UserRoute.LOGIN);
        } catch (IOException exception) {
            statusLabel.setText("Không thể quay lại đăng nhập: " + exception.getMessage());
        }
    }
}
