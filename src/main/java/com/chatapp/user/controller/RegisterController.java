package com.chatapp.user.controller;

import java.io.IOException;

import com.chatapp.user.auth.AuthFormPresenter;
import com.chatapp.user.auth.AuthFailure;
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

public class RegisterController {

    @FXML
    private TextField emailField;

    @FXML
    private TextField usernameField;

    @FXML
    private TextField fullNameField;

    @FXML
    private PasswordField passwordField;

    @FXML
    private PasswordField confirmPasswordField;

    @FXML
    private Button submitButton;

    @FXML
    private Label errorLabel;

    @FXML
    private Button brandButton;

    private final UserSession session = UserSession.instance();
    private final ChatClientAuthGateway gateway = new ChatClientAuthGateway();
    private boolean endingSession;

    private AuthFormPresenter presenter;
    private AuthFormPresenter.StateListener stateListener;

    @FXML
    private void initialize() {
        hideError();

        presenter = new AuthFormPresenter(
            gateway, session, Platform::runLater
        );
        stateListener = this::applyState;
        presenter.addStateListener(stateListener);
    }

    @FXML
    private void handleRegister() {
        if (presenter.state() == AuthFormPresenter.State.SUCCEEDED) {
            handleLogin();
            return;
        }
        hideError();
        presenter.register(
            fullNameField.getText(),
            usernameField.getText(),
            emailField.getText(),
            passwordField.getText(),
            confirmPasswordField.getText()
        );
    }

    @FXML
    private void handleLogin() {
        if (endingSession || presenter.state() == AuthFormPresenter.State.PROCESSING) return;
        var current = session.current();
        if (presenter.state() == AuthFormPresenter.State.SUCCEEDED && current.isPresent()) {
            endingSession = true;
            submitButton.setDisable(true);
            gateway.logout(current.get().sessionToken()).whenCompleteAsync((ignored, failure) -> {
                endingSession = false;
                submitButton.setDisable(false);
                if (failure != null) {
                    showError("Tài khoản đã được tạo. " + AuthFailure.message(failure));
                    return;
                }
                session.clear();
                navigate(UserRoute.LOGIN);
            }, Platform::runLater);
            return;
        }
        navigate(UserRoute.LOGIN);
    }

    @FXML
    private void handleBrand() {
        handleLogin();
    }

    private void applyState(AuthFormPresenter.State state, String error) {
        submitButton.setDisable(state == AuthFormPresenter.State.PROCESSING);
        if (state == AuthFormPresenter.State.FAILED) {
            showError(error);
        } else if (state == AuthFormPresenter.State.SUCCEEDED) {
            hideError();
            handleLogin();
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
        try {
            Stage stage = (Stage) emailField
                .getScene()
                .getWindow();

            UserNavigator.show(stage, route);
            gateway.close();
        } catch (IOException exception) {
            showError("Không thể mở màn hình: " + exception.getMessage());
        }
    }
}
