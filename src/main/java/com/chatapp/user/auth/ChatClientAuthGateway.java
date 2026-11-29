package com.chatapp.user.auth;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * AUTH-01 client boundary over the project TCP/JSON contract.
 *
 * <p>One newline-terminated JSON request per call, one response with the same
 * requestId. All I/O runs on a virtual thread, never on the JavaFX thread.
 * When CORE-02 lands its shared ChatClient, only this adapter needs to change.
 */
public final class ChatClientAuthGateway implements AuthGateway {

    static final int PROTOCOL_VERSION = 1;
    static final String LOGIN_TYPE = "AUTH_LOGIN";
    static final String REGISTER_TYPE = "AUTH_REGISTER";
    static final String LOGOUT_TYPE = "AUTH_LOGOUT";

    private static final int MAX_RESPONSE_CHARS = 1_000_000;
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
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("identifier", request.identifier());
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

    @Override
    public void close() {
        closed.set(true);
    }

    private CompletableFuture<AuthResult> exchange(String type, ObjectNode payload) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(
                new AuthFailure("CLOSED", "Kết nối xác thực đã được đóng.")
            );
        }
        String requestId = type + "-" + UUID.randomUUID();
        ObjectNode request = MAPPER.createObjectNode();
        request.put("version", PROTOCOL_VERSION);
        request.put("type", type);
        request.put("requestId", requestId);
        request.set("payload", payload);

        String line;
        try {
            line = MAPPER.writeValueAsString(request);
        } catch (JsonProcessingException exception) {
            return CompletableFuture.failedFuture(
                new AuthFailure("BAD_REQUEST", "Không thể tạo yêu cầu đăng nhập.")
            );
        }
        return CompletableFuture.supplyAsync(
            () -> sendAndRead(line, requestId), IO_EXECUTOR
        );
    }

    private AuthResult sendAndRead(String requestLine, String requestId) {
        int timeoutMillis = (int) timeout.toMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8))) {

                writer.write(requestLine);
                writer.newLine();
                writer.flush();

                String responseLine = reader.readLine();
                if (responseLine == null) {
                    throw new AuthFailure("NO_RESPONSE", "Server không phản hồi yêu cầu.");
                }
                if (responseLine.length() > MAX_RESPONSE_CHARS) {
                    throw new AuthFailure("OVERSIZE", "Phản hồi từ server quá lớn.");
                }
                return parseResponse(responseLine, requestId);
            }
        } catch (AuthFailure failure) {
            throw failure;
        } catch (SocketTimeoutException exception) {
            throw new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời. Vui lòng thử lại.");
        } catch (IOException exception) {
            throw new AuthFailure("NETWORK", "Không thể kết nối đến server. Vui lòng kiểm tra server và thử lại.");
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
            firstText(result, "role")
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
