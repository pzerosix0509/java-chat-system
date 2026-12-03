package com.chatapp.user.controller;

import java.io.IOException;

import com.chatapp.user.auth.AuthFormPresenter;
import com.chatapp.user.auth.ChatClientAuthGateway;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.session.UserSession;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;

public class LoginController {

    @FXML
    private TextField usernameField;

    @FXML
    private PasswordField passwordField;

    @FXML
    private TextField visiblePasswordField;

    @FXML
    private Button passwordVisibilityButton;

    @FXML
    private FontIcon passwordVisibilityIcon;

    @FXML
    private Button brandButton;

    @FXML
    private Button submitButton;

    @FXML
    private Label errorLabel;

    @FXML private Label loginNoticeLabel;

    private final UserSession session = UserSession.instance();
    private final ChatClientAuthGateway gateway = new ChatClientAuthGateway();

    private AuthFormPresenter presenter;
    private AuthFormPresenter.StateListener stateListener;
    private boolean passwordVisible;

    @FXML
    private void initialize() {
        visiblePasswordField.textProperty()
            .bindBidirectional(passwordField.textProperty());
        hideError();
        session.takeLoginNotice().ifPresent(notice -> {
            loginNoticeLabel.setText(notice);
            loginNoticeLabel.setManaged(true);
            loginNoticeLabel.setVisible(true);
        });

        presenter = new AuthFormPresenter(
            gateway, session, Platform::runLater
        );
        stateListener = this::applyState;
        presenter.addStateListener(stateListener);
    }

    @FXML
    private void togglePasswordVisibility() {
        passwordVisible = !passwordVisible;

        passwordField.setVisible(!passwordVisible);
        passwordField.setManaged(!passwordVisible);
        visiblePasswordField.setVisible(passwordVisible);
        visiblePasswordField.setManaged(passwordVisible);

        passwordVisibilityIcon.setIconLiteral(
            passwordVisible ? "fas-eye-slash" : "fas-eye"
        );

        TextField active = passwordVisible
            ? visiblePasswordField
            : passwordField;
        active.requestFocus();
        active.positionCaret(active.getText().length());
    }

    @FXML
    private void handleLogin() {
        hideError();
        loginNoticeLabel.setManaged(false);
        loginNoticeLabel.setVisible(false);
        presenter.login(usernameField.getText(), passwordField.getText());
    }

    @FXML
    private void handleForgotPassword() {
        navigate(UserRoute.FORGOT_PASSWORD);
    }

    @FXML
    private void handleRegister() {
        navigate(UserRoute.REGISTER);
    }

    private void applyState(AuthFormPresenter.State state, String error) {
        submitButton.setDisable(state == AuthFormPresenter.State.PROCESSING);
        if (state == AuthFormPresenter.State.FAILED) {
            showError(error);
        } else if (state == AuthFormPresenter.State.SUCCEEDED) {
            hideError();
            navigate(UserRoute.MAIN_LAYOUT);
        } else {
            hideError();
        }
    }

    private void showError(String message) {
        errorLabel.setText(message == null ? "" : message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
    }

    private void hideError() {
        errorLabel.setText("");
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
    }

    private void navigate(UserRoute route) {
        if (presenter.state() == AuthFormPresenter.State.PROCESSING) return;
        try {
            Stage stage = (Stage) usernameField
                .getScene()
                .getWindow();

            if (route == UserRoute.MAIN_LAYOUT) {
                session.attach(gateway.takeConnection(session.current().orElseThrow().sessionToken()));
                UserNavigator.showMain(stage, false);
            } else {
                UserNavigator.show(stage, route);
            }
            gateway.close();
        } catch (IOException exception) {
            showError("Không thể mở màn hình: " + exception.getMessage());
        }
    }
}
