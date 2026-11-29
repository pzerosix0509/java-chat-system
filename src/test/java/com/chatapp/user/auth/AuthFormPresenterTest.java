package com.chatapp.user.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.chatapp.user.session.UserSession;

import org.junit.jupiter.api.Test;

class AuthFormPresenterTest {

    @Test
    void invalidLoginIsRejectedBeforeCallingGateway() {
        FakeGateway gateway = new FakeGateway();
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session);
        List<String> states = new ArrayList<>();
        presenter.addStateListener((state, error) -> states.add(state + ":" + error));

        presenter.login("   ", "secret12");

        assertEquals(0, gateway.loginCalls);
        assertEquals(AuthFormPresenter.State.FAILED, presenter.state());
        assertTrue(presenter.error().contains("email"));
        assertTrue(session.current().isEmpty());
        assertEquals(1, states.size());
    }

    @Test
    void successfulLoginStoresServerIssuedSession() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = CompletableFuture.completedFuture(user("tok-1", "USER"));
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session);

        presenter.login("  hieu  ", "secret12");

        assertEquals(1, gateway.loginCalls);
        assertEquals("hieu", gateway.loginRequest.identifier());
        assertEquals("secret12", gateway.loginRequest.password());
        assertEquals(AuthFormPresenter.State.SUCCEEDED, presenter.state());
        assertTrue(session.current().isPresent());
        assertEquals("tok-1", session.current().orElseThrow().sessionToken());
    }

    @Test
    void serverFailureKeepsSessionEmptyAndShowsServerMessage() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = CompletableFuture.failedFuture(
            new AuthFailure("INVALID_CREDENTIALS", "Tên đăng nhập hoặc mật khẩu không đúng.")
        );
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session);

        presenter.login("hieu", "wrong-password");

        assertEquals(AuthFormPresenter.State.FAILED, presenter.state());
        assertEquals("Tên đăng nhập hoặc mật khẩu không đúng.", presenter.error());
        assertTrue(session.current().isEmpty());
    }

    @Test
    void secondSubmitWhileProcessingIsIgnored() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = new CompletableFuture<>();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, new UserSession());

        presenter.login("hieu", "secret12");
        presenter.login("hieu", "secret12");

        assertEquals(1, gateway.loginCalls);
        assertEquals(AuthFormPresenter.State.PROCESSING, presenter.state());
    }

    @Test
    void uiExecutorControlsWhenAsyncResultIsApplied() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = CompletableFuture.completedFuture(user("tok-2", "USER"));
        List<Runnable> queued = new ArrayList<>();
        Consumer<Runnable> executor = queued::add;
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session, executor);

        presenter.login("hieu", "secret12");
        assertEquals(AuthFormPresenter.State.PROCESSING, presenter.state());
        assertTrue(session.current().isEmpty());

        assertEquals(1, queued.size());
        queued.get(0).run();
        assertEquals(AuthFormPresenter.State.SUCCEEDED, presenter.state());
        assertTrue(session.current().isPresent());
    }

    @Test
    void adminIdentityIsRejectedByUserApplication() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = CompletableFuture.completedFuture(user("tok-admin", "ADMIN"));
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session);

        presenter.login("admin", "secret12");

        assertEquals(AuthFormPresenter.State.FAILED, presenter.state());
        assertTrue(presenter.error().contains("quản trị"));
        assertTrue(session.current().isEmpty());
    }

    @Test
    void invalidRegisterDoesNotCallGateway() {
        FakeGateway gateway = new FakeGateway();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, new UserSession());

        presenter.register("Hieu", "hieu_1", "hieu@example.com", "secret12", "different");

        assertEquals(0, gateway.registerCalls);
        assertEquals(AuthFormPresenter.State.FAILED, presenter.state());
        assertTrue(presenter.error().contains("khớp"));
    }

    @Test
    void successfulRegisterMovesPresenterToSuccessWithTrimmedFields() {
        FakeGateway gateway = new FakeGateway();
        gateway.next = CompletableFuture.completedFuture(user("tok-3", "USER"));
        UserSession session = new UserSession();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, session);

        presenter.register(
            "  Hieu  ", "  hieu_1 ", " hieu@example.com ", "secret12", "secret12"
        );

        assertEquals(1, gateway.registerCalls);
        assertEquals("Hieu", gateway.registerRequest.fullName());
        assertEquals("hieu_1", gateway.registerRequest.username());
        assertEquals("hieu@example.com", gateway.registerRequest.email());
        assertEquals(AuthFormPresenter.State.SUCCEEDED, presenter.state());
        assertTrue(session.current().isPresent());
    }

    @Test
    void synchronousGatewayExceptionBecomesUserPresentableFailure() {
        FakeGateway gateway = new FakeGateway();
        gateway.throwOnLogin = new IllegalStateException("socket bug");
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, new UserSession());

        presenter.login("hieu", "secret12");

        assertEquals(AuthFormPresenter.State.FAILED, presenter.state());
        assertFalse(presenter.error().isBlank());
    }

    @Test
    void listenerCanBeRemoved() {
        FakeGateway gateway = new FakeGateway();
        AuthFormPresenter presenter = new AuthFormPresenter(gateway, new UserSession());
        List<String> states = new ArrayList<>();
        AuthFormPresenter.StateListener listener = (state, error) -> states.add(state.name());
        presenter.addStateListener(listener);
        assertTrue(presenter.removeStateListener(listener));

        presenter.login(" ", "x");

        assertTrue(states.isEmpty());
    }

    private static AuthResult user(String token, String role) {
        return new AuthResult(token, 42L, "hieu", "Hieu", role);
    }

    private static final class FakeGateway implements AuthGateway {
        private CompletableFuture<AuthResult> next = CompletableFuture.completedFuture(
            user("unused", "USER")
        );
        private RuntimeException throwOnLogin;
        private LoginRequest loginRequest;
        private RegisterRequest registerRequest;
        private int loginCalls;
        private int registerCalls;

        @Override
        public CompletableFuture<AuthResult> login(LoginRequest request) {
            loginCalls++;
            loginRequest = request;
            if (throwOnLogin != null) {
                throw throwOnLogin;
            }
            return next;
        }

        @Override
        public CompletableFuture<AuthResult> register(RegisterRequest request) {
            registerCalls++;
            registerRequest = request;
            return next;
        }

        @Override
        public CompletableFuture<Void> logout(String sessionToken) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
