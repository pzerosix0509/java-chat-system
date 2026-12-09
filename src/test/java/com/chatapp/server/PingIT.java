package com.chatapp.server;

import com.chatapp.common.network.*;
import java.io.*;
import java.net.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PingIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    void exchangesFramesAndPushAcrossPersistentConnections() throws Exception {
        var router = new MessageRouter();
        router.registerPublic("TEST_PUSH", (payload, events) -> {
            events.send("CHAT_MESSAGE", payload);
            return payload;
        });
        var listenerCloses = new AtomicInteger();
        var listener = new ServerSocket(0, 8, InetAddress.getLoopbackAddress()) {
            @Override public void close() throws IOException {
                listenerCloses.incrementAndGet();
                super.close();
            }
        };
        String host = listener.getInetAddress().getHostAddress();
        int port = listener.getLocalPort();
        try (var server = new ChatServer(listener, router)) {
            var serving = CompletableFuture.runAsync(() -> {
                try { server.serve(); } catch (IOException ex) { throw new UncheckedIOException(ex); }
            });
            try (var client = new ChatClient(host, port, TIMEOUT);
                 var broken = new Socket(host, port)) {
                broken.setSoTimeout(5000);
                broken.getOutputStream().write("{invalid}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                assertEquals("MALFORMED", Protocol.read(broken.getInputStream()).at("/error/code").asText());
                assertEquals(-1, broken.getInputStream().read());

                var event = new CompletableFuture<String>();
                var payload = Protocol.object().put("text", "Chào Phú 👋\nDòng hai").put("n", 17);
                try (var subscription = client.onEvent(p -> event.complete(p.at("/payload/text").textValue()))) {
                    var ping = client.request("PING", Protocol.object(), TIMEOUT);
                    var echo = client.request("ECHO", payload, TIMEOUT);
                    assertEquals(payload, echo.get().get("result"));
                    assertEquals("PONG", ping.get().at("/result/type").asText());
                    assertNotEquals(echo.get().get("requestId"), ping.get().get("requestId"));
                    assertEquals(payload, client.request("TEST_PUSH", payload, TIMEOUT).get().get("result"));
                    assertEquals(payload.get("text").textValue(), event.get(5, TimeUnit.SECONDS));
                }
                var failure = assertThrows(ExecutionException.class,
                    () -> client.request("NOT_REGISTERED", payload, TIMEOUT).get());
                assertEquals("UNKNOWN_TYPE", ((Protocol.Failure) failure.getCause()).code());
            }
            server.close();
            serving.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, listenerCloses.get(), "Server teardown must run once across all close paths");
    }

    @Test
    void matchesReorderedRepliesAndExpiresMissingReply() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var client = new ChatClient(listener.getInetAddress().getHostAddress(), listener.getLocalPort(), TIMEOUT);
             var peer = listener.accept()) {
            peer.setSoTimeout(5000);
            var input = new BufferedInputStream(peer.getInputStream());
            var first = client.request("A", Protocol.object(), TIMEOUT);
            var second = client.request("B", Protocol.object(), TIMEOUT);
            var a = Protocol.read(input);
            var b = Protocol.read(input);
            for (var packet : java.util.List.of(b, a)) {
                Protocol.write(peer.getOutputStream(), Protocol.success(packet.get("requestId").asText(),
                    Protocol.object().put("received", packet.get("type").asText())));
            }
            assertEquals("A", first.get().at("/result/received").asText());
            assertEquals("B", second.get().at("/result/received").asText());
            var expired = client.request("SILENT", Protocol.object(), Duration.ofMillis(100));
            assertInstanceOf(TimeoutException.class, assertThrows(ExecutionException.class, expired::get).getCause());
            var pending = client.request("WAIT", Protocol.object(), TIMEOUT);
            client.close();
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, pending::get).getCause());
        }
    }
    @Test void malformedServerPacketsDisconnectAndFailPendingRequests() throws Exception {
        for (String malformed : java.util.List.of(
                "{\"version\":2}",
                "{\"version\":1,\"type\":\"EVENT\",\"event\":\"PRIVATE\",\"payload\":null}",
                "{\"version\":1,\"type\":\"RESPONSE\",\"requestId\":\"id\",\"ok\":true,\"result\":[]}",
                "{\"version\":1,\"type\":\"RESPONSE\",\"requestId\":\"id\",\"ok\":false,\"error\":{}}")) {
            try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                 var client = new ChatClient(listener.getInetAddress().getHostAddress(), listener.getLocalPort(), TIMEOUT);
                 var peer = listener.accept()) {
                peer.setSoTimeout(5000);
                var disconnected = new CompletableFuture<Void>();
                client.onDisconnect(() -> disconnected.complete(null));
                var pending = client.request("WAIT", Protocol.object(), TIMEOUT);
                Protocol.read(peer.getInputStream());
                peer.getOutputStream().write((malformed + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                peer.getOutputStream().flush();
                assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS)).getCause());
                disconnected.get(5, TimeUnit.SECONDS);
                assertTrue(client.isClosed());
            }
        }
    }

}
