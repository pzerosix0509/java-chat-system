package com.chatapp.user.session;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthResult;

/** UI-side session. Listeners are explicit so logout can detach them. */
public final class UserSession {

    private static final UserSession INSTANCE = new UserSession();

    private final List<Consumer<Optional<AuthResult>>> listeners = new CopyOnWriteArrayList<>();
    private volatile AuthResult current;

    public static UserSession instance() {
        return INSTANCE;
    }

    public void set(AuthResult result) {
        current = result;
        publish();
    }

    public Optional<AuthResult> current() {
        return Optional.ofNullable(current);
    }

    public void clear() {
        current = null;
        publish();
    }

    public void addListener(Consumer<Optional<AuthResult>> listener) {
        listeners.add(listener);
    }

    public boolean removeListener(Consumer<Optional<AuthResult>> listener) {
        return listeners.remove(listener);
    }

    public int listenerCount() {
        return listeners.size();
    }

    private void publish() {
        Optional<AuthResult> snapshot = Optional.ofNullable(current);
        listeners.forEach(listener -> listener.accept(snapshot));
    }
}
