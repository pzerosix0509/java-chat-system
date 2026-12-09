package com.chatapp.user.component;

import java.io.IOException;

import com.lottie4j.core.exception.LottieFileException;
import com.lottie4j.core.file.LottieFileLoader;
import com.lottie4j.fxplayer.LottiePlayer;
import com.lottie4j.fxplayer.util.FrameTiming;

import javafx.animation.AnimationTimer;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Plays the bundled Lottie illustration while the login window is showing. */
public final class LoginAnimation extends StackPane {

    private static final Logger LOGGER = LoggerFactory.getLogger(LoginAnimation.class);
    private static final String ANIMATION = "/animation/login-animation.json";
    // Leave room for JavaFX pulses that arrive slightly ahead of a 60 Hz interval.
    private static final long MIN_RENDER_INTERVAL_NANOS = 15_000_000L;

    public LoginAnimation() {
        try (var input = LoginAnimation.class.getResourceAsStream(ANIMATION)) {
            if (input == null) {
                throw new IOException("Missing classpath resource " + ANIMATION);
            }

            var animation = LottieFileLoader.load(input);
            LottiePlayer player = new LottiePlayer(animation);
            player.setBackgroundColor(Color.TRANSPARENT);
            player.setManaged(false);
            player.widthProperty().bind(widthProperty());
            player.heightProperty().bind(heightProperty());
            setMouseTransparent(true);
            getChildren().add(player);

            int firstFrame = FrameTiming.getInPoint(animation);
            int frameCount = FrameTiming.getOutPointExclusive(animation) - firstFrame;
            double framesPerNano = FrameTiming.getFrameRate(animation) / 1_000_000_000.0;
            AnimationTimer playback = new AnimationTimer() {
                private long startedAt;
                private long lastRenderedAt;

                @Override
                public void start() {
                    startedAt = 0;
                    super.start();
                }

                @Override
                public void handle(long now) {
                    if (startedAt == 0) {
                        startedAt = now;
                        lastRenderedAt = now - MIN_RENDER_INTERVAL_NANOS;
                    }
                    if (now - lastRenderedAt < MIN_RENDER_INTERVAL_NANOS) {
                        return;
                    }
                    long elapsed = now - startedAt;
                    lastRenderedAt = now;
                    // Preserve subframes through the exclusive out point and carry time across loops.
                    double frame = firstFrame + (elapsed * framesPerNano) % frameCount;
                    player.currentFrameProperty().set(frame);
                    player.render(frame);
                }
            };

            sceneProperty()
                .flatMap(Scene::windowProperty)
                .flatMap(Window::showingProperty)
                .orElse(false)
                .addListener((observable, previous, showing) -> {
                    if (showing) {
                        playback.start();
                    } else {
                        playback.stop();
                    }
                });
        } catch (IOException | LottieFileException | RuntimeException exception) {
            LOGGER.warn("Cannot play the login animation", exception);
            setManaged(false);
        }
    }
}
