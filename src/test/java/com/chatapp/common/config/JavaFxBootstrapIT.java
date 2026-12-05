package com.chatapp.common.config;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.admin.AdminApp;
import com.chatapp.user.UserApp;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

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
                 UserRoute.CHAT,
                 UserRoute.FRIENDS,
                 UserRoute.ONLINE_FRIENDS,
                 UserRoute.SEARCH_USERS,
                 UserRoute.GROUPS,
                 UserRoute.CREATE_GROUP,
                 UserRoute.GROUP_SETTINGS,
                 UserRoute.PROFILE,
                UserRoute.CHANGE_PASSWORD
            )) {
                Parent page = UserNavigator.createLoader(route.getFxmlPath()).load();
                assertNotNull(page, "FXML failed: " + route.getFxmlPath());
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
