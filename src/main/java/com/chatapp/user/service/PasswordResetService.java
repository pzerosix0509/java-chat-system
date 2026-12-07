package com.chatapp.user.service;

import com.chatapp.common.config.ConfigLoader;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class PasswordResetService {
    private static final Executor IO = Executors.newVirtualThreadPerTaskExecutor();
    private static final Duration TIMEOUT = Duration.ofSeconds(75);

    public record Request(String id, int retryAfterSeconds, boolean queued) {}

    public CompletableFuture<Request> requestOtp(String email) {
        return request(DomainRequest.AUTH_RESET_REQUEST, Protocol.object().put("email", email))
            .thenApply(result -> new Request(result.path("requestId").asText(),
                result.path("retryAfterSeconds").asInt(60), result.path("queued").asBoolean()));
    }

    public CompletableFuture<Void> confirmOtp(String email, List<String> requestIds, String otp) {
        var payload = Protocol.object().put("requestId", requestIds.getFirst()).put("email", email).put("otp", otp);
        var previous = payload.putArray("previousRequestIds");
        requestIds.stream().skip(1).forEach(previous::add);
        return request(DomainRequest.AUTH_RESET_CONFIRM, payload).thenApply(ignored -> null);
    }

    private CompletableFuture<JsonNode> request(DomainRequest type, ObjectNode payload) {
        return CompletableFuture.supplyAsync(() -> {
            var endpoint = ConfigLoader.load().server();
            try (var client = new ChatClient(endpoint.host(), endpoint.port(), Duration.ofSeconds(5))) {
                return client.request(type.name(), payload, TIMEOUT).join().path("result");
            } catch (CompletionException failure) {
                if (failure.getCause() instanceof Protocol.Failure remote) {
                    throw new AuthFailure(remote.code(), remote.getMessage());
                }
                throw new AuthFailure("NETWORK", "Chưa xác nhận được kết quả. Vui lòng yêu cầu mã mới.");
            } catch (IOException failure) {
                throw new AuthFailure("NETWORK", "Chưa xác nhận được kết quả. Vui lòng yêu cầu mã mới.");
            }
        }, IO);
    }
}
