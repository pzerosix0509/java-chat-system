package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthValidation;
import com.chatapp.user.service.PasswordService;
import com.chatapp.user.session.UserSession;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;

public final class ChangePasswordController {
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private final UserSession session = UserSession.instance();

    @FXML private PasswordField currentPasswordInput;
    @FXML private PasswordField newPasswordInput;
    @FXML private PasswordField confirmPasswordInput;
    @FXML private Label passwordStatusLabel;
    @FXML private ProgressIndicator saveProgress;
    @FXML private Button saveButton;

    @FXML
    private void handleSave() {
        if (saveButton.isDisabled()) return;

        String current = currentPasswordInput.getText();
        String next = newPasswordInput.getText();
        var problem = AuthValidation.validatePasswordChange(current, next, confirmPasswordInput.getText());
        if (problem.isPresent()) {
            showStatus(problem.get(), true);
            return;
        }

        var transport = session.transport();
        if (transport == null || session.current().isEmpty()) {
            session.clear();
            return;
        }

        setSaving(true);
        showStatus("Đang đổi mật khẩu…", false);
        new PasswordService(transport).changePassword(current, next).whenCompleteAsync((ignored, error) -> {
            if (session.transport() != transport) return;
            if (error == null) {
                clearInputs();
                session.clearWithLoginNotice("Đổi mật khẩu thành công. Hãy đăng nhập bằng mật khẩu mới.");
                return;
            }

            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause instanceof AuthFailure failure && "INVALID_SESSION".equals(failure.code())) {
                clearInputs();
                session.clear();
                return;
            }

            setSaving(false);
            if (currentPasswordInput.getScene() == null) return;
            showStatus(AuthFailure.message(error), true);
            if (cause instanceof AuthFailure failure && "INVALID_CREDENTIALS".equals(failure.code())) {
                currentPasswordInput.clear();
                currentPasswordInput.requestFocus();
            }
        }, Platform::runLater);
    }

    private void setSaving(boolean saving) {
        currentPasswordInput.setDisable(saving);
        newPasswordInput.setDisable(saving);
        confirmPasswordInput.setDisable(saving);
        saveButton.setDisable(saving);
        saveProgress.setVisible(saving);
        saveProgress.setManaged(saving);
    }

    private void showStatus(String message, boolean error) {
        passwordStatusLabel.setText(message);
        passwordStatusLabel.pseudoClassStateChanged(ERROR, error);
        passwordStatusLabel.setVisible(true);
        passwordStatusLabel.setManaged(true);
    }

    private void clearInputs() {
        currentPasswordInput.clear();
        newPasswordInput.clear();
        confirmPasswordInput.clear();
    }
}
