package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProtocolTest {
    @Test
    void fragmentedAndCoalescedFramesSurviveRoundTrip() throws Exception {
        var output = new ByteArrayOutputStream();
        var packet = Protocol.request("ECHO", "r42", Protocol.object().put("text", "Chào 👋\nDòng hai"));
        Protocol.write(output, packet);
        Protocol.write(output, packet);
        byte[] bytes = output.toByteArray();
        var input = new BufferedInputStream(new SequenceInputStream(
            new ByteArrayInputStream(bytes, 0, 7), new ByteArrayInputStream(bytes, 7, bytes.length - 7)));
        assertEquals(packet, Protocol.read(input));
        assertEquals(packet, Protocol.read(input));
        assertNull(Protocol.read(input));
    }

    @Test
    void enforcesExactByteBoundaryAndRejectsMalformedFrames() throws Exception {
        String exact = "{}" + " ".repeat(Protocol.MAX_FRAME_BYTES - 2);
        assertTrue(Protocol.read(input(exact + "\n")).isObject());
        assertEquals("OVERSIZE", assertThrows(Protocol.Failure.class,
            () -> Protocol.read(input(exact + " \n"))).code());
        for (String bad : Arrays.asList("[]\n", "{", "{bad}\n", "{}{}\n", "\n", "{\"type\":\"PING\",\"type\":\"ADMIN\"}\n")) {
            assertEquals("MALFORMED", assertThrows(Protocol.Failure.class,
                    () -> Protocol.read(input(bad))).code());
        }
    }

    @Test
    void invalidRequestsNeverInvokeHandler() throws Exception {
        var router = new MessageRouter();
        router.register("CHECK", (payload, events) -> { throw new AssertionError("unexpected invocation"); });
        var packet = Protocol.request("CHECK", "id", Protocol.object());
        var wrongVersion = router.route(packet.deepCopy().put("version", 2), null);
        assertEquals("id", wrongVersion.path("requestId").asText());
        assertEquals("VERSION", wrongVersion.at("/error/code").asText());
        assertEquals("BAD_REQUEST", router.route(packet.deepCopy().put("requestId", ""), null).at("/error/code").asText());
        assertEquals("UNKNOWN_TYPE", router.route(packet.deepCopy().put("type", "X"), null).at("/error/code").asText());
    }

    @Test
    void protectedHandlersFailClosedWithoutSessionManager() throws Exception {
        var router = new MessageRouter();
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        router.register("ADMIN_LIST_USERS", (payload, peer) -> {
            called.set(true);
            return Protocol.object().put("private", "data");
        });
        var response = router.route(Protocol.request("ADMIN_LIST_USERS", "id", Protocol.object()), null);
        assertEquals("INVALID_SESSION", response.at("/error/code").asText());
        assertFalse(called.get());
    }

    private static InputStream input(String frame) {
        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void successAndDomainErrorsUseTheOriginalId() throws Exception {
        var router = new MessageRouter();
        var payload = Protocol.object().put("text", "Hi");
        var request = Protocol.request("ECHO", "r1", payload);
        assertEquals(Protocol.success("r1", payload), router.route(request, null));
        assertEquals("PONG", router.route(request.deepCopy().put("type", "PING"), null).at("/result/type").asText());
        router.registerPublic("DENY", (p, events) -> { throw new Protocol.Failure("DENIED", "Access denied"); });
        assertEquals("DENIED", router.route(request.deepCopy().put("type", "DENY"), null).at("/error/code").asText());
        router.registerPublic("BROKEN", (p, events) -> { throw new IllegalStateException(); });
        assertEquals("INTERNAL", router.route(request.deepCopy().put("type", "BROKEN"), null).at("/error/code").asText());
        assertThrows(IllegalArgumentException.class, () -> router.register("PING", (p, e) -> p));
        for (String field : Arrays.asList("requestId", "payload", "type")) {
            var invalid = request.deepCopy();
            invalid.remove(field);
            assertEquals("BAD_REQUEST", router.route(invalid, null).at("/error/code").asText());
        }
        assertTrue(router.route(request.deepCopy().put("requestId", "a".repeat(129)), null).get("requestId").isNull());
        assertEquals(payload, Protocol.event("CHAT_MESSAGE", payload).get("payload"));
        assertThrows(Protocol.Failure.class, () -> Protocol.write(new ByteArrayOutputStream(),
                payload.put("text", "a".repeat(Protocol.MAX_FRAME_BYTES))));
    }
}
