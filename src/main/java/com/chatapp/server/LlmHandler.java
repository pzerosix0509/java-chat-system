package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.llm.LlmLimits;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles LLM assist requests (rewrite / suggest reply). */
public final class LlmHandler {
    private static final Logger LOG = LoggerFactory.getLogger(LlmHandler.class);
    private final AccountAuthService accountAuth;
    private final LlmService llm;

    public LlmHandler(AccountAuthService accountAuth, LlmService llm) {
        this.accountAuth = accountAuth;
        this.llm = llm;
    }

    public void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.LLM_REWRITE.name(), (payload, peer) -> handle(router, payload, peer, false));
        router.register(DomainRequest.LLM_SUGGEST.name(), (payload, peer) -> handle(router, payload, peer, true));
    }

    private ObjectNode handle(MessageRouter router, ObjectNode payload, MessageRouter.Events peer, boolean suggest) throws Protocol.Failure {
        long userId = router.authenticatedUserId(peer);
        accountAuth.requireUserRole(userId);
        String text = payload.path("text").isTextual() ? payload.path("text").textValue() : "";
        String mode = payload.has("mode") ? payload.path("mode").textValue() : "REWRITE";
        try {
            if (suggest) {
                String input = payload.path("input").textValue();
                var context = payload.path("context");
                validateContext(input, context);
                var reply = Protocol.object();
                var options = reply.putArray("options");
                llm.suggest(userId, context, input.strip()).options().forEach(options::add);
                if (reply.toString().getBytes(StandardCharsets.UTF_8).length > Protocol.MAX_FRAME_BYTES - 2048) {
                    throw new LlmClient.ProviderFailure("LLM_FORMAT", "Gợi ý quá dài. Vui lòng thử lại.");
                }
                return reply;
            }
            if (mode == null) throw new IllegalArgumentException("Unsupported LLM mode.");
            LlmClient.Result result = llm.assist(userId, mode, text);
            return Protocol.object().put("text", result.text()).put("mode", "SUGGEST_REPLY".equalsIgnoreCase(mode) ? "SUGGEST_REPLY" : "REWRITE");
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", "Nội dung hoặc yêu cầu LLM không hợp lệ.");
        } catch (IllegalStateException failure) {
            throw new Protocol.Failure("CONFIG", "LLM chưa sẵn sàng. Vui lòng kiểm tra cấu hình server.");
        } catch (LlmClient.ProviderFailure failure) {
            throw new Protocol.Failure(failure.code(), failure.getMessage());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Protocol.Failure("LLM_ERROR", "Yêu cầu LLM đã bị gián đoạn.");
        } catch (Exception failure) {
            LOG.warn("LLM assist failed ({})", failure.getClass().getSimpleName());
            throw new Protocol.Failure("LLM_ERROR", "Không thể gọi LLM lúc này. Vui lòng thử lại.");
        }
    }

    private static void validateContext(String input, JsonNode context) {
        if (input == null || input.length() > LlmLimits.INPUT_LENGTH || input.indexOf(0) >= 0
                || !context.isArray() || context.size() > LlmLimits.RECENT_MESSAGES
                || (input.isBlank() && context.isEmpty())) {
            throw new IllegalArgumentException("Invalid suggestion request");
        }
        for (var message : context) {
            String text = message.path("text").textValue();
            var sender = message.path("senderId");
            if (message.size() != 3 || !message.path("mine").isBoolean() || !sender.isIntegralNumber()
                    || !sender.canConvertToLong() || sender.longValue() <= 0
                    || text == null || text.isBlank() || text.length() > LlmLimits.INPUT_LENGTH || text.indexOf(0) >= 0) {
                throw new IllegalArgumentException("Invalid context message");
            }
        }
    }
}
