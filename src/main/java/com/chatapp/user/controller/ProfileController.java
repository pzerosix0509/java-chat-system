package com.chatapp.user.controller;

import com.chatapp.common.dto.UserProfile;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.component.AvatarView;
import com.chatapp.user.service.ProfileService;
import com.chatapp.user.session.UserSession;

import java.util.Locale;
import java.util.concurrent.CompletionException;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;

import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;

import com.chatapp.common.dto.ProfileUpdate;
import com.chatapp.user.auth.AuthValidation;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

import javafx.util.converter.LocalDateStringConverter;

public class ProfileController {
    @FXML private StackPane profileAvatar;
    @FXML private Button backButton;
    @FXML private Node profileNavigation;
    @FXML private Node profileEditActions;
    @FXML private Label privacyTitle;
    @FXML private VBox privacyCard;
    @FXML private Button editButton;
    @FXML private Label profileStatusLabel;
    @FXML private Label displayNameLabel;
    @FXML private Label handleLabel;
    @FXML private Label emailLabel;
    @FXML private Label usernameLabel;
    @FXML private Label fullNameLabel;
    @FXML private Label addressLabel;
    @FXML private Label birthDateLabel;
    @FXML private Label genderLabel;
    @FXML private VBox profileReadCard;
    @FXML private VBox profileEditForm;
    @FXML private TextField fullNameInput;
    @FXML private TextField addressInput;
    @FXML private DatePicker birthDateInput;
    @FXML private ComboBox<String> genderInput;
    @FXML private TextField emailInput;

    private UserProfile loadedProfile;
    private ProfileService profiles;

    private final UserSession session = UserSession.instance();
    private Runnable backAction;

    @FXML
    private void initialize() {
        genderInput.getItems().setAll(
                "MALE", "FEMALE", "OTHER", "PREFER_NOT_TO_SAY"
        );
        birthDateInput.setConverter(new LocalDateStringConverter(
                DateTimeFormatter.ISO_LOCAL_DATE,
                DateTimeFormatter.ISO_LOCAL_DATE
        ));
    }

    void onShow(Runnable backAction) {
        this.backAction = backAction;
        loadProfile(null);
    }

    void onShowFriend(long friendId) {
        for (var node : List.of(profileNavigation, profileEditActions, privacyTitle, privacyCard, profileReadCard)) {
            node.setVisible(false);
            node.setManaged(false);
        }
        loadProfile(friendId);
    }

    private void loadProfile(Long friendId) {
        boolean viewingFriend = friendId != null;
        editButton.setDisable(true);

        String token = session.current()
                .map(AuthResult::sessionToken)
                .orElse("");

        var transport = session.transport();
        if (token.isBlank() || transport == null) {
            if (viewingFriend) {
                profileStatusLabel.setText("Không có phiên kết nối để tải hồ sơ.");
            } else {
                session.clear();
            }
            return;
        }

        profileStatusLabel.setText("Đang tải hồ sơ…");

        profiles = new ProfileService(transport);

        var request = viewingFriend ? profiles.loadFriendProfile(friendId) : profiles.loadProfile();
        request.whenCompleteAsync((profile, error) -> {
            String currentToken = session.current()
                    .map(AuthResult::sessionToken)
                    .orElse("");

            var scene = backButton.getScene();
            if (scene == null || !token.equals(currentToken)
                    || (viewingFriend && (scene.getWindow() == null || !scene.getWindow().isShowing()))) {
                return;
            }

            if (error != null) {
                Throwable cause = error instanceof CompletionException
                        ? error.getCause()
                        : error;

                if (cause instanceof AuthFailure failure
                        && "INVALID_SESSION".equals(failure.code())) {
                    session.clear();
                    return;
                }

                profileStatusLabel.setText(AuthFailure.message(error));
                return;
            }

            displayProfile(profile);
            profileStatusLabel.setText("");
            if (viewingFriend) {
                profileReadCard.setManaged(true);
                profileReadCard.setVisible(true);
            } else {
                loadedProfile = profile;
                editButton.setDisable(false);
            }
        }, Platform::runLater);
    }

    private void displayProfile(UserProfile profile) {
        displayNameLabel.setText(profile.fullname());
        handleLabel.setText("@" + profile.username());
        emailLabel.setText(profile.email());
        usernameLabel.setText(profile.username());
        fullNameLabel.setText(profile.fullname());

        String address = profile.address();
        addressLabel.setText(
                address == null || address.isBlank() ? "Chưa cập nhật" : address
        );
        birthDateLabel.setText(
                profile.birthDate() == null ? "Chưa cập nhật" : profile.birthDate().toString()
        );
        genderLabel.setText(profile.gender());

        String avatarText = profile.username().isBlank()
                ? "?"
                : profile.username().substring(0, 1).toUpperCase(Locale.ROOT);
        profileAvatar.getChildren().setAll(
                new AvatarView(avatarText, "#FF7700", false, 113)
        );
    }
    @FXML
    private void handleEdit() {
        if (loadedProfile == null) {
            return;
        }

        fullNameInput.setText(loadedProfile.fullname());
        addressInput.setText(loadedProfile.address() == null ? "" : loadedProfile.address());
        birthDateInput.setValue(loadedProfile.birthDate());
        genderInput.setValue(loadedProfile.gender());
        emailInput.setText(loadedProfile.email());
        profileStatusLabel.setText("");

        showEditMode(true);
    }

    @FXML
    private void handleCancelEdit() {
        profileStatusLabel.setText("");
        showEditMode(false);
    }

    private void showEditMode(boolean editing) {
    profileEditForm.setVisible(editing);
    profileEditForm.setManaged(editing);
    editButton.setDisable(editing);

    profileReadCard.setVisible(!editing);
    profileReadCard.setManaged(!editing);
    }

    @FXML
    private void handleSave() {
        if (loadedProfile == null || profileEditForm.isDisabled()) {
            return;
        }

        try {
            birthDateInput.commitValue();
        } catch (DateTimeParseException failure) {
            profileStatusLabel.setText("Ngày sinh không hợp lệ. Hãy nhập theo dạng YYYY-MM-DD.");
            return;
        }

        ProfileUpdate update = new ProfileUpdate(
                fullNameInput.getText(),
                addressInput.getText(),
                birthDateInput.getValue(),
                genderInput.getValue(),
                emailInput.getText()
        );

        var validationError = AuthValidation.validateProfileUpdate(update, LocalDate.now());
        if (validationError.isPresent()) {
            profileStatusLabel.setText(validationError.get());
            return;
        }

        String token = session.current()
                .map(AuthResult::sessionToken)
                .orElse("");

        if (token.isBlank()) {
            session.clear();
            return;
        }

        profileEditForm.setDisable(true);
        profileStatusLabel.setText("Đang lưu hồ sơ…");

        profiles.updateProfile(update).whenCompleteAsync((saved, error) -> {
            String currentToken = session.current()
                    .map(AuthResult::sessionToken)
                    .orElse("");

            if (backButton.getScene() == null || !token.equals(currentToken)) {
                return;
            }

            profileEditForm.setDisable(false);

            if (error != null) {
                Throwable cause = error instanceof CompletionException
                        ? error.getCause()
                        : error;

                if (cause instanceof AuthFailure failure
                        && "INVALID_SESSION".equals(failure.code())) {
                    session.clear();
                    return;
                }

                profileStatusLabel.setText(AuthFailure.message(error));
                return;
            }

            loadedProfile = saved;
            displayProfile(saved);
            showEditMode(false);
            profileStatusLabel.setText("Đã lưu hồ sơ.");
        }, Platform::runLater);
    }

    @FXML
    private void handleBack() {
        if (backAction != null) {
            backAction.run();
        }
    }
}
