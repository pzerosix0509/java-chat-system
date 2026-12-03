package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthValidation;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.PasswordResetService;
import com.chatapp.user.session.UserSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletionException;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

public final class ForgotPasswordController {
    private final PasswordResetService service = new PasswordResetService();
    private final Timeline timer = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), ignored -> updateCountdown()));
    private String requestId;
    private String email;
    private Instant resendAt = Instant.EPOCH;
    private boolean busy;

    @FXML private VBox emailForm;
    @FXML private VBox otpForm;
    @FXML private TextField emailField;
    @FXML private TextField otpField;
    @FXML private Label statusLabel;
    @FXML private Button sendButton;
    @FXML private Button resendButton;
    @FXML private Button confirmButton;
    @FXML private ProgressIndicator progress;

    @FXML private void initialize() {
        otpField.setTextFormatter(new TextFormatter<String>(change ->
            change.getControlNewText().matches("[0-9]{0,6}") ? change : null));
        timer.setCycleCount(Timeline.INDEFINITE);
        emailField.sceneProperty().addListener((observable, previous, current) -> {
            if (current == null) timer.stop();
        });
    }

    @FXML private void handleSend() {
        if (busy) return;
        email = AuthValidation.trim(emailField.getText());
        if (!AuthValidation.validEmail(email)) {
            statusLabel.setText("Vui lòng nhập email hợp lệ.");
            return;
        }
        requestOtp();
    }

    @FXML private void handleResend() {
        if (!busy && !Instant.now().isBefore(resendAt)) requestOtp();
    }

    private void requestOtp() {
        setBusy(true);
        statusLabel.setText("Đang yêu cầu mã…");
        service.requestOtp(email).whenCompleteAsync((request, error) -> {
            if (!isCurrentScene()) return;
            setBusy(false);
            if (error != null) {
                statusLabel.setText(AuthFailure.message(error));
                return;
            }
            resendAt = Instant.now().plusSeconds(request.retryAfterSeconds());
            if (request.queued() || requestId == null) {
                requestId = request.id();
                otpField.clear();
            }
            emailForm.setVisible(false);
            emailForm.setManaged(false);
            otpForm.setManaged(true);
            otpForm.setVisible(true);
            sendButton.setDefaultButton(false);
            confirmButton.setDefaultButton(true);
            confirmButton.setDisable(false);
            statusLabel.setText("Nếu email đủ điều kiện, bạn sẽ nhận được mã có hiệu lực trong 5 phút.");
            otpField.requestFocus();
            timer.play();
            updateCountdown();
        }, Platform::runLater);
    }

    @FXML private void handleConfirm() {
        if (busy || requestId == null) return;
        String otp = otpField.getText();
        if (!otp.matches("[0-9]{6}")) {
            statusLabel.setText("Nhập đủ 6 chữ số trong email.");
            return;
        }
        setBusy(true);
        statusLabel.setText("Đang xác minh mã…");
        service.confirmOtp(requestId, otp).whenCompleteAsync((ignored, error) -> {
            if (!isCurrentScene()) return;
            setBusy(false);
            if (error == null) {
                UserSession.instance().clearWithLoginNotice("Đã đặt lại mật khẩu. Hãy đăng nhập bằng mật khẩu mới trong email.");
                navigateToLogin();
                return;
            }
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause instanceof AuthFailure failure &&
                    ("RESET_RETRY_REQUIRED".equals(failure.code()) || "NETWORK".equals(failure.code()))) {
                requestId = null;
                confirmButton.setDisable(true);
            }
            otpField.clear();
            statusLabel.setText(AuthFailure.message(error));
        }, Platform::runLater);
    }

    @FXML private void navigateToLogin() {
        try {
            timer.stop();
            UserNavigator.show((Stage) emailField.getScene().getWindow(), UserRoute.LOGIN);
        } catch (IOException failure) {
            statusLabel.setText("Không mở được màn hình đăng nhập.");
        }
    }

    private boolean isCurrentScene() {
        var scene = emailField.getScene();
        return scene != null && scene.getWindow() != null && scene.getWindow().getScene() == scene;
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        emailField.setDisable(busy);
        otpField.setDisable(busy);
        sendButton.setDisable(busy);
        confirmButton.setDisable(busy || requestId == null);
        progress.setVisible(busy);
        progress.setManaged(busy);
        updateCountdown();
    }

    private void updateCountdown() {
        long remaining = Math.max(0, (Duration.between(Instant.now(), resendAt).toMillis() + 999) / 1000);
        resendButton.setDisable(busy || remaining > 0);
        resendButton.setText(remaining == 0 ? "Gửi lại mã" : "Gửi lại sau " + remaining + " giây");
        if (remaining == 0) timer.stop();
    }
}
