package com.chatapp.user.controller;

import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.common.util.NumberUtil;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.stage.Stage;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;


public class ForgotPasswordOtpController {

    @FXML
    private TextField otpField;

    @FXML
    private Button brandButton;

    @FXML
    private Hyperlink sendAgainLink;

    @FXML
    private Label otpTimer;

    private Timeline otpTimerTimeline;
    private Instant otpStartTime;
    private Instant otpEndTime;

    private static final long TEMPORARY_OTP_VALIDITY_SECONDS = 10 * 60;

    @FXML
    private void handleSubmitOtp(){
        var result = NumberUtil.isPositiveInteger(otpField.getText()) ?
                        UserRoute.FORGOT_SUCCESS : UserRoute.FORGOT_FAIL;
        navigate(result);
    }

    /**
     * Starts the OTP countdown using the timestamps returned by the backend.
     *
     * <p>The timestamps are instants so that the countdown is not affected by
     * the client's local time zone. This method is the integration point for
     * the resend response.</p>
     */
    public void setOtpTimeWindow(Instant startTime, Instant endTime) {
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            stopOtpTimer();
            sendAgainLink.setDisable(false);
            return;
        }

        otpStartTime = startTime;
        otpEndTime = endTime;
        updateOtpTimer();

        if (remainingSeconds() > 0) {
            stopOtpTimer();
            otpTimerTimeline = new Timeline(new KeyFrame(
                    javafx.util.Duration.seconds(1), event -> updateOtpTimer()));
            otpTimerTimeline.setCycleCount(Timeline.INDEFINITE);
            otpTimerTimeline.play();
            sendAgainLink.setDisable(true);
        }
    }

    @FXML
    private void handleSendAgain() {
        // Replace this temporary window with the backend resend request. Once
        // its response arrives, call setOtpTimeWindow(startTime, endTime).
        Instant startTime = Instant.now();
        setOtpTimeWindow(startTime,
                startTime.plusSeconds(TEMPORARY_OTP_VALIDITY_SECONDS));
    }

    private void updateOtpTimer() {
        long seconds = remainingSeconds();
        long minutes = seconds / 60;
        long remainingSeconds = seconds % 60;
        otpTimer.setText(String.format("%02d:%02d", minutes, remainingSeconds));

        if (seconds == 0) {
            stopOtpTimer();
            sendAgainLink.setDisable(false);
        }
    }

    private long remainingSeconds() {
        if (otpStartTime == null || otpEndTime == null
                || !Instant.now().isBefore(otpEndTime)) {
            return 0;
        }

        return (long) Math.ceil(Duration.between(Instant.now(), otpEndTime)
                .toMillis() / 1000.0);
    }

    private void stopOtpTimer() {
        if (otpTimerTimeline != null) {
            otpTimerTimeline.stop();
            otpTimerTimeline = null;
        }
    }

    @FXML
    private void handleBrand() {
        navigate(UserRoute.REGISTER);
    }

    private void navigate(UserRoute route) {
        try {
            Stage stage = (Stage) otpField
                .getScene()
                .getWindow();
            UserNavigator.show(stage, route);
        } catch (IOException exception) {
            exception.printStackTrace();
        }
    }
}
