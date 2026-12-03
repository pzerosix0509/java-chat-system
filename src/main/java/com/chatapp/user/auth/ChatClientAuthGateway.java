package com.chatapp.user.auth;

import com.chatapp.common.network.HeartbeatTask;
import java.time.Duration;
import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * AUTH-01 client boundary over the project TCP/JSON contract.
 *
 * <p>One newline-terminated JSON request per call, one response with the same
 * requestId. All I/O runs on a virtual thread, never on the JavaFX thread.
 * Transport and request correlation are provided by the shared ChatClient.
 */
public final class ChatClientAuthGateway implements AuthGateway {

    static final int PROTOCOL_VERSION = Protocol.VERSION;
    static final String LOGIN_TYPE = DomainRequest.AUTH_LOGIN.name();
    static final String REGISTER_TYPE = DomainRequest.AUTH_REGISTER.name();
    static final String LOGOUT_TYPE = DomainRequest.AUTH_LOGOUT.name();

    private ChatClient connection;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(8);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Executor IO_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final String host;
    private final int port;
    private final Duration timeout;
    private final AtomicBoolean closed = new AtomicBoolean();

    public ChatClientAuthGateway() {
        this(readEndpoint(), DEFAULT_TIMEOUT);
    }

    private ChatClientAuthGateway(Endpoint endpoint, Duration timeout) {
        this(endpoint.host(), endpoint.port(), timeout);
    }

    public ChatClientAuthGateway(String host, int port, Duration timeout) {
        this.host = host;
        this.port = port;
        this.timeout = timeout;
    }

    private static Endpoint readEndpoint() {
        AppConfig.Server server = ConfigLoader.load().server();
        return new Endpoint(server.host(), server.port());
    }

    private record Endpoint(String host, int port) {
    }

    @Override
    public CompletableFuture<AuthResult> login(LoginRequest request) {
        return login(request, "USER");
    }

    public CompletableFuture<AuthResult> login(LoginRequest request, String role) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("identifier", request.identifier());
        payload.put("role", role);
        payload.put("password", request.password());
        return exchange(LOGIN_TYPE, payload);
    }

    @Override
    public CompletableFuture<AuthResult> register(RegisterRequest request) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("fullName", request.fullName());
        payload.put("username", request.username());
        payload.put("email", request.email());
        payload.put("password", request.password());
        return exchange(REGISTER_TYPE, payload);
    }

    @Override
    public CompletableFuture<Void> logout(String sessionToken) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("sessionToken", sessionToken == null ? "" : sessionToken);
        return exchange(LOGOUT_TYPE, payload).thenApply(result -> null);
    }

    public CompletableFuture<Void> logout(String token, HeartbeatTask session) {
        if (session == null) return logout(token);
        return session.request(LOGOUT_TYPE, Protocol.object().put("sessionToken", token))
            .thenAccept(reply -> {}).exceptionallyCompose(failure -> logout(token));
    }

    @Override
    public synchronized void close() {
        closed.set(true);
        if (connection != null) connection.close();
    }

    public synchronized HeartbeatTask takeConnection(String token) {
        var client = java.util.Objects.requireNonNull(connection, "Login must complete before socket handoff");
        connection = null;
        return new HeartbeatTask(client, host, port, token, timeout,
            ConfigLoader.load().server().heartbeatSeconds());
    }

    private CompletableFuture<AuthResult> exchange(String type, ObjectNode payload) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(
                new AuthFailure("CLOSED", "Kết nối xác thực đã được đóng.")
            );
        }
        return CompletableFuture.supplyAsync(this::connection, IO_EXECUTOR)
            .thenCompose(client -> client.request(type, payload, timeout))
            .handle((response, failure) -> {
                if (failure != null) {
                    Throwable cause = failure;
                    while (cause instanceof CompletionException) cause = cause.getCause();
                    if (cause instanceof Protocol.Failure remote && LOGOUT_TYPE.equals(type)
                            && "INVALID_SESSION".equals(remote.code())) return null;
                    if (cause instanceof Protocol.Failure remote)
                        throw new AuthFailure(remote.code(), remote.getMessage());
                    if (cause instanceof TimeoutException || cause instanceof java.net.SocketTimeoutException)
                        throw new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
                    throw new AuthFailure("NETWORK", "Không thể kết nối đến server.");
                }
                if (LOGOUT_TYPE.equals(type)) return null;
                return parseResponse(response.toString(), response.get("requestId").textValue());
            });
    }

    private synchronized ChatClient connection() {
        if (closed.get()) throw new AuthFailure("CLOSED", "Kết nối xác thực đã được đóng.");
        try {
            if (connection == null || connection.isClosed()) connection = new ChatClient(host, port, timeout);
            return connection;
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
    }
    /** Package-private for protocol unit tests; no socket involved. */
    static AuthResult parseResponse(String json, String expectedRequestId) {
        JsonNode node;
        try {
            node = MAPPER.readTree(json);
        } catch (IOException exception) {
            throw new AuthFailure("MALFORMED", "Phản hồi từ server không hợp lệ.");
        }
        if (node == null || !node.isObject()) {
            throw new AuthFailure("MALFORMED", "Phản hồi từ server không hợp lệ.");
        }
        if (node.path("version").asInt(-1) != PROTOCOL_VERSION) {
            throw new AuthFailure("VERSION", "Phiên bản giao thức không tương thích.");
        }
        if (!expectedRequestId.equals(node.path("requestId").asText())) {
            throw new AuthFailure("REQUEST_ID", "Phản hồi không khớp với yêu cầu.");
        }
        if (!node.path("ok").asBoolean(false)) {
            JsonNode error = node.path("error");
            throw new AuthFailure(
                error.path("code").asText("UNKNOWN"),
                error.path("message").asText("Server từ chối yêu cầu.")
            );
        }
        JsonNode result = node.path("result");
        String token = firstText(result, "sessionToken", "token");
        if (token.isBlank()) {
            throw new AuthFailure("NO_SESSION", "Server không trả về phiên đăng nhập.");
        }
        return new AuthResult(
            token,
            result.path("userId").asLong(result.path("id").asLong(0L)),
            firstText(result, "username", "login"),
            firstText(result, "fullName", "name"),
            firstText(result, "role"),
            firstText(result, "email")
        );
    }

    private static String firstText(JsonNode node, String... names) {
        for (String name : names) {
            String value = node.path(name).asText("").trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }
}
