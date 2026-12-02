package com.chatapp.user.controller;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthGateway;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.auth.ChatClientAuthGateway;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.session.UserSession;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/** Authenticated shell: shared content host, navigation entries and logout. */
public class MainLayoutController {

    @FXML
    private StackPane contentHost;

    @FXML
    private Label statusLabel;

    private final UserSession session = UserSession.instance();

    private AuthGateway gateway;
    private Consumer<Optional<AuthResult>> sessionListener;
    private UserRoute currentRoute;
    private boolean groupMode;
    private boolean loggingOut;

    @FXML
    private void initialize() {
        gateway = new ChatClientAuthGateway();
        sessionListener = value -> {
            if (value.isEmpty()) {
                detach();
                showLogin();
            }
        };
        session.addListener(sessionListener);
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
            : gateway.logout(token);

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

    private void showRoute(UserRoute route) {
        if (route == currentRoute) {
            return;
        }
        try {
            FXMLLoader loader = UserNavigator.createLoader(route.getFxmlPath());
            Parent page = loader.load();
            contentHost.getChildren().setAll(page);
            currentRoute = route;
            statusLabel.setText("");
        } catch (IOException exception) {
            statusLabel.setText("Không thể mở màn hình: " + exception.getMessage());
        }
    }

    private void detach() {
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
