package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Shared between connections; register domain handlers at server startup. */
public final class MessageRouter {
    @FunctionalInterface public interface Events {
        void send(String topic, ObjectNode payload) throws IOException;
    }
    @FunctionalInterface public interface Handler {
        ObjectNode handle(ObjectNode payload, Events events) throws IOException;
    }

    private final Map<String, Handler> handlers = new ConcurrentHashMap<>();

    public MessageRouter() {
        register("PING", (payload, events) -> Protocol.object().put("type", "PONG"));
        register("ECHO", (payload, events) -> payload);
    }

    public void register(String type, Handler handler) {
        if (handlers.putIfAbsent(type, handler) != null)
            throw new IllegalArgumentException("Duplicate handler for " + type);
    }

    ObjectNode route(ObjectNode request, Events events) throws IOException {
        String id = request.path("requestId").textValue();
        try {
            Protocol.checkVersion(request);
            if (id == null || id.isBlank() || id.length() > 128
                    || !(request.get("payload") instanceof ObjectNode payload)
                    || !request.path("type").isTextual())
                throw new Protocol.Failure("BAD_REQUEST", "Expected requestId, type and object payload");
            Handler handler = handlers.get(request.get("type").textValue());
            if (handler == null) throw new Protocol.Failure("UNKNOWN_TYPE", "Unsupported request type");
            return Protocol.success(id, handler.handle(payload, events));
        } catch (Protocol.Failure failure) {
            return Protocol.error(id != null && id.length() <= 128 ? id : null, failure);
        } catch (RuntimeException failure) {
            return Protocol.error(id, new Protocol.Failure("INTERNAL", "Handler failed"));
        }
    }
}
