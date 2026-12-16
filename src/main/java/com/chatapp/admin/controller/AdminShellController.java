package com.chatapp.admin.controller;

import java.io.IOException;
import java.util.List;

import com.chatapp.admin.dto.AdminProfile;
import com.chatapp.admin.service.AdminAuthService;
import com.chatapp.user.auth.AuthFailure;
import javafx.application.Platform;
import com.chatapp.admin.dto.GroupRow;
import com.chatapp.admin.service.GroupAdminService;
import com.chatapp.admin.dto.SpamReportRow;
import com.chatapp.admin.service.SpamReportService;
import com.chatapp.admin.service.StatisticsService;
import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.navigation.AdminNavigator;
import com.chatapp.admin.navigation.AdminRoute;

import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.animation.PauseTransition;
import javafx.util.Duration;
import javafx.stage.Stage;

public class AdminShellController {
    private AdminAuthService authService;
    private boolean loggingOut;

    public void setAuthService(AdminAuthService authService) {
        this.authService = authService;
        com.chatapp.admin.service.UserManagementService.getInstance().attach(authService.transport());
        if (dashboardController != null) dashboardController.load(new StatisticsService(authService.transport()));
        authService.transport().observe(state -> Platform.runLater(() -> {
            if (loggingOut || contentHost.getScene() == null) return;
            switch (state) {
                case ONLINE -> {
                    if ("Đang kết nối lại…".equals(pageTitleLabel.getText())) pageTitleLabel.setText("Đã kết nối.");
                }
                case RECONNECTING -> pageTitleLabel.setText("Đang kết nối lại…");
                default -> {
                    Stage stage = (Stage) contentHost.getScene().getWindow();
                    if (stage == null) return;
                    try {
                        com.chatapp.admin.service.UserManagementService.getInstance().attach(null);
                        AdminNavigator.showLogin(stage);
                        var label = (Label) stage.getScene().lookup("#errorLabel");
                        label.setText(state.message());
                        label.setVisible(true);
                        label.setManaged(true);
                    } catch (IOException failure) { stage.close(); }
                }
            }
        }));
    }

    @FXML
    private StackPane contentHost;

    @FXML
    private Label pageTitleLabel;

    @FXML
    private Button dashboardButton;

    @FXML
    private Button usersButton;

    @FXML
    private Button loginHistoryButton;

    @FXML
    private Button groupsButton;

    @FXML
    private Button spamReportsButton;

    @FXML
    private Button newUsersButton;

    @FXML
    private Button friendRelationsButton;

    @FXML
    private Button activeUsersButton;

    @FXML
    private Label adminInitialsLabel;

    @FXML
    private Label adminNameLabel;

    @FXML
    private Label adminEmailLabel;

    @FXML
    private Label topbarAdminInitialsLabel;

    @FXML
    private Label topbarAdminNameLabel;

    @FXML
    private Label topbarAdminRoleLabel;

    private List<Button> navigationButtons;

    private AdminProfile adminProfile;

    private AdminDashboardController dashboardController;

    private UserRow selectedUser;

    private long selectedGroupId;
    private GroupAdminService.Filters groupFilters = GroupAdminService.Filters.DEFAULT;

    private long selectedSpamReportId;
    private SpamReportService.Filters spamFilters = SpamReportService.Filters.DEFAULT;

    private Label toastLabel;

    private PauseTransition toastTimer;

    @FXML
    private void initialize() {
        navigationButtons = List.of(
            dashboardButton,
            usersButton,
            loginHistoryButton,
            groupsButton,
            spamReportsButton,
            newUsersButton,
            friendRelationsButton,
            activeUsersButton
        );

        navigate(AdminRoute.DASHBOARD, dashboardButton);
    }

    @FXML
    private void showDashboard() {
        navigate(AdminRoute.DASHBOARD, dashboardButton);
    }

    @FXML
    private void showUsers() {
        navigate(AdminRoute.USERS, usersButton);
    }

    @FXML
    private void showLoginHistory() {
        navigate(AdminRoute.LOGIN_HISTORY, loginHistoryButton);
    }

    @FXML
    private void showGroups() {
        navigate(AdminRoute.GROUPS, groupsButton);
    }

    @FXML
    private void showSpamReports() {
        navigate(AdminRoute.SPAM_REPORTS, spamReportsButton);
    }

    @FXML
    private void showNewUsers() {
        navigate(AdminRoute.NEW_USERS, newUsersButton);
    }

    @FXML
    private void showFriendRelations() {
        navigate(AdminRoute.FRIEND_COUNTS, friendRelationsButton);
    }

    @FXML
    private void showActiveUsers() {
        navigate(AdminRoute.ACTIVE_USERS, activeUsersButton);
    }

    private void navigate(
        AdminRoute route,
        Button selectedButton
    ) {
        try {
            FXMLLoader loader = AdminNavigator.showRoute(
                contentHost,
                route
            );

            configureLoadedController(route, loader);
            activateMenu(selectedButton, route.getTitle());
        } catch (IOException exception) {
            System.err.println(
                "Không thể mở route: " + route.name()
            );
            exception.printStackTrace();
        }
    }

    private void configureLoadedController(
        AdminRoute route,
        FXMLLoader loader
    ) {
        dashboardController = null;

        if (route == AdminRoute.DASHBOARD) {
            dashboardController = loader.getController();
            dashboardController.setNavigationHandler(
                this::navigateFromDashboard
            );

            if (adminProfile != null) {
                dashboardController.setAdminProfile(adminProfile);
            }
            if (authService != null) dashboardController.load(new StatisticsService(authService.transport()));
            return;
        }

        if (route == AdminRoute.ACTIVE_USERS && authService != null) {
            loader.<ActiveUsersController>getController().load(new StatisticsService(authService.transport()));
            return;
        }
        if (route == AdminRoute.NEW_USERS && authService != null) {
            loader.<NewUsersController>getController().load(new StatisticsService(authService.transport()));
            return;
        }
        if (route == AdminRoute.FRIEND_COUNTS && authService != null) {
            loader.<FriendCountsController>getController().load(new StatisticsService(authService.transport()));
            return;
        }

        if (route == AdminRoute.USERS) {
            UserManagementController controller = loader.getController();
            controller.setViewUserHandler(this::showUserDetail);
            return;
        }

        if (route == AdminRoute.USER_DETAIL) {
            UserDetailController controller = loader.getController();
            controller.setUser(selectedUser);
            controller.setBackHandler(
                () -> navigate(AdminRoute.USERS, usersButton)
            );
            controller.setDeletedHandler(
                () -> navigate(AdminRoute.USERS, usersButton)
            );
            return;
        }

        if (route == AdminRoute.GROUPS) {
            GroupListController controller = loader.getController();
            controller.setViewGroupHandler(group -> {
                groupFilters = controller.appliedFilters();
                showGroupDetail(group);
            });
            if (authService != null) controller.load(new GroupAdminService(authService.transport()), groupFilters);
            return;
        }

        if (route == AdminRoute.GROUP_DETAIL) {
            GroupDetailController controller = loader.getController();
            if (authService != null) controller.load(new GroupAdminService(authService.transport()), selectedGroupId);
            controller.setBackHandler(
                () -> navigate(AdminRoute.GROUPS, groupsButton)
            );
            return;
        }

        if (route == AdminRoute.SPAM_REPORTS) {
            SpamReportsController controller = loader.getController();
            controller.setViewReportHandler(report -> {
                spamFilters = controller.appliedFilters();
                showSpamReportDetail(report);
            });
            if (authService != null) controller.load(new SpamReportService(authService.transport()), spamFilters);
            return;
        }

        if (route == AdminRoute.SPAM_REPORT_DETAIL) {
            SpamReportDetailController controller = loader.getController();
            if (authService != null) controller.load(new SpamReportService(authService.transport()), selectedSpamReportId);
            controller.setBackHandler(
                () -> navigate(AdminRoute.SPAM_REPORTS, spamReportsButton)
            );
            controller.setToastHandler(this::showToast);
            installToastNode();
        }
    }

    private void showUserDetail(UserRow user) {
        selectedUser = user;
        navigate(AdminRoute.USER_DETAIL, usersButton);
    }

    private void showGroupDetail(GroupRow group) {
        selectedGroupId = group.getId();
        navigate(AdminRoute.GROUP_DETAIL, groupsButton);
    }

    private void showSpamReportDetail(SpamReportRow report) {
        selectedSpamReportId = report.id();
        navigate(AdminRoute.SPAM_REPORT_DETAIL, spamReportsButton);
    }

    private void installToastNode() {
        if (toastLabel == null) {
            toastLabel = new Label();
            toastLabel.getStyleClass().add("admin-toast");
            toastLabel.setManaged(false);
            toastLabel.setVisible(false);
            StackPane.setAlignment(
                toastLabel,
                javafx.geometry.Pos.BOTTOM_RIGHT
            );
            StackPane.setMargin(
                toastLabel,
                new javafx.geometry.Insets(0, 18, 18, 0)
            );
        }
        if (!contentHost.getChildren().contains(toastLabel)) {
            contentHost.getChildren().add(toastLabel);
        }
    }

    private void showToast(String message) {
        installToastNode();
        toastLabel.setText(message);
        toastLabel.setManaged(true);
        toastLabel.setVisible(true);
        if (toastTimer != null) {
            toastTimer.stop();
        }
        toastTimer = new PauseTransition(Duration.millis(2200));
        toastTimer.setOnFinished(event -> {
            toastLabel.setVisible(false);
            toastLabel.setManaged(false);
        });
        toastTimer.playFromStart();
    }

    private void navigateFromDashboard(AdminRoute route) {
        Button targetButton = switch (route) {
            case USERS, USER_DETAIL -> usersButton;
            case LOGIN_HISTORY -> loginHistoryButton;
            case GROUPS, GROUP_DETAIL -> groupsButton;
            case SPAM_REPORTS, SPAM_REPORT_DETAIL ->
                spamReportsButton;
            case NEW_USERS -> newUsersButton;
            case FRIEND_COUNTS -> friendRelationsButton;
            case ACTIVE_USERS -> activeUsersButton;
            case DASHBOARD -> dashboardButton;
        };

        navigate(route, targetButton);
    }

    @FXML
    private void handleLogout() {
        if (loggingOut) return;
        loggingOut = true;
        Stage stage = (Stage) contentHost
            .getScene()
            .getWindow();

        authService.logout().whenCompleteAsync((ignored, failure) -> {
            loggingOut = false;
            if (failure != null) {
                pageTitleLabel.setText(AuthFailure.message(failure));
                return;
            }
            try {
                com.chatapp.admin.service.UserManagementService.getInstance().attach(null);
                AdminNavigator.showLogin(stage);
            } catch (IOException exception) {
                stage.close();
            }
        }, Platform::runLater);
    }

    private void activateMenu(
        Button selectedButton,
        String pageTitle
    ) {
        for (Button button : navigationButtons) {
            button.getStyleClass().remove(
                "nav-button-active"
            );
        }

        if (!selectedButton
                .getStyleClass()
                .contains("nav-button-active")) {

            selectedButton
                .getStyleClass()
                .add("nav-button-active");
        }

        pageTitleLabel.setText(pageTitle);
    }

    public void setAdminProfile(AdminProfile profile) {
        adminProfile = profile;

        adminInitialsLabel.setText(profile.avatarText());
        adminNameLabel.setText(profile.displayName());
        adminEmailLabel.setText(profile.email());

        topbarAdminInitialsLabel.setText(
            profile.avatarText()
        );
        topbarAdminNameLabel.setText(
            profile.displayName()
        );
        topbarAdminRoleLabel.setText(profile.role());

        if (dashboardController != null) {
            dashboardController.setAdminProfile(profile);
        }
    }
}
