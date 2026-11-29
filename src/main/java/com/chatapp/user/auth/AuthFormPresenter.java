package com.chatapp.user.auth;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.chatapp.user.session.UserSession;

/**
 * UI-agnostic state machine for login/register. The JavaFX controllers pass
 * {@code Platform::runLater} as the UI executor; tests use a direct executor.
 */
public final class AuthFormPresenter {

    public enum State { IDLE, PROCESSING, SUCCEEDED, FAILED }

    @FunctionalInterface
    public interface StateListener {
        void onState(State state, String error);
    }

    private final AuthGateway gateway;
    private final UserSession session;
    private final Consumer<Runnable> uiExecutor;
    private final List<StateListener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = State.IDLE;
    private volatile String error;

    public AuthFormPresenter(AuthGateway gateway, UserSession session) {
        this(gateway, session, Runnable::run);
    }

    public AuthFormPresenter(
        AuthGateway gateway,
        UserSession session,
        Consumer<Runnable> uiExecutor
    ) {
        this.gateway = gateway;
        this.session = session;
        this.uiExecutor = uiExecutor;
    }

    public void addStateListener(StateListener listener) {
        listeners.add(listener);
    }

    public boolean removeStateListener(StateListener listener) {
        return listeners.remove(listener);
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    public void login(String identifier, String password) {
        Optional<String> problem = AuthValidation.validateLogin(identifier, password);
        if (problem.isPresent()) {
            transition(State.FAILED, problem.get());
            return;
        }
        submit(() -> gateway.login(
            new LoginRequest(AuthValidation.trim(identifier), password)
        ));
    }

    public void register(
        String fullName, String username, String email,
        String password, String confirmPassword
    ) {
        Optional<String> problem = AuthValidation.validateRegister(
            fullName, username, email, password, confirmPassword
        );
        if (problem.isPresent()) {
            transition(State.FAILED, problem.get());
            return;
        }
        submit(() -> gateway.register(new RegisterRequest(
            AuthValidation.trim(fullName),
            AuthValidation.trim(username),
            AuthValidation.trim(email),
            password,
            confirmPassword
        )));
    }

    private void submit(java.util.concurrent.Callable<CompletableFuture<AuthResult>> call) {
        if (state == State.PROCESSING) {
            return;
        }
        transition(State.PROCESSING, null);
        CompletableFuture<AuthResult> future;
        try {
            future = call.call();
        } catch (Exception exception) {
            transition(State.FAILED, AuthFailure.message(exception));
            return;
        }
        if (future == null) {
            transition(State.FAILED, "Server không trả về kết quả.");
            return;
        }
        future.whenComplete((result, throwable) ->
            uiExecutor.accept(() -> complete(result, throwable))
        );
    }

    private void complete(AuthResult result, Throwable throwable) {
        if (throwable != null) {
            transition(State.FAILED, AuthFailure.message(throwable));
            return;
        }
        if (result == null || result.sessionToken() == null
            || result.sessionToken().isBlank()) {
            transition(State.FAILED, "Phiên đăng nhập không hợp lệ.");
            return;
        }
        if (result.isAdmin()) {
            transition(State.FAILED, "Tài khoản quản trị không thể dùng trong ứng dụng User.");
            return;
        }
        session.set(result);
        transition(State.SUCCEEDED, null);
    }

    private void transition(State next, String message) {
        state = next;
        error = message;
        listeners.forEach(listener -> listener.onState(next, message));
    }
}
