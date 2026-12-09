package com.chatapp.common.network;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TransportTest {
    @TempDir static Path temp;
    static SSLContext serverContext, trusted, untrusted;
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    @BeforeAll static void certificates() throws Exception {
        Path store = temp.resolve("server.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool").toString();
        var process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-storetype", "PKCS12",
            "-keystore", store.toString(), "-storepass", "test-only-password", "-noprompt")
            .redirectErrorStream(true).redirectOutput(temp.resolve("keytool.log").toFile()).start();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(store)) { keys.load(input, "test-only-password".toCharArray()); }
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, "test-only-password".toCharArray());
        serverContext = SSLContext.getInstance("TLS");
        serverContext.init(km.getKeyManagers(), null, null);
        var trust = KeyStore.getInstance("PKCS12"); trust.load(null, null);
        trust.setCertificateEntry("server", keys.getCertificate("server"));
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tm.init(trust);
        trusted = SSLContext.getInstance("TLS"); trusted.init(null, tm.getTrustManagers(), null);
        untrusted = SSLContext.getInstance("TLS"); untrusted.init(null, null, null);
    }

    @Test void defaultsAndInvalidModesAreExplicit() throws Exception {
        String old = System.getProperty("chatapp.transport");
        try {
            System.setProperty("chatapp.transport", "loopback"); assertEquals("loopback", Transport.mode());
            System.setProperty("chatapp.transport", "tls"); assertEquals("tls", Transport.mode());
            System.setProperty("chatapp.transport", "plain"); assertThrows(IOException.class, Transport::mode);
        } finally { restore(old); }
        assertThrows(IOException.class, () -> Transport.requireAllowed(new InetSocketAddress("127.0.0.1", 1), "invalid"));
        assertThrows(IOException.class, () -> Transport.requireAllowed(InetSocketAddress.createUnresolved("unresolved", 1), "tls"));
    }

    @Test void plaintextCannotBindOrConnectBeyondLoopback() throws Exception {
        assertThrows(IOException.class, () -> Transport.listen("0.0.0.0", 0, "loopback", null));
        assertThrows(IOException.class, () -> Transport.connect("192.0.2.1", 1234, TIMEOUT, "loopback", null));
        assertThrows(IllegalArgumentException.class, () -> Transport.connect("localhost", 1234, Duration.ZERO, "loopback", null));
        assertThrows(IOException.class, () -> Transport.connect("127.0.0.1", 0, TIMEOUT, "loopback", null));
        try (var listener = Transport.listen("127.0.0.1", 0, "loopback", null)) {
            assertThrows(IOException.class, () -> Transport.listen("127.0.0.1", listener.getLocalPort(), "loopback", null));
            try (var client = Transport.connect("127.0.0.1", listener.getLocalPort(), TIMEOUT, "loopback", null);
                 var peer = listener.accept()) { assertTrue(client.isConnected()); }
        }
    }

    @Test void productionClientExchangesProtocolOverAuthenticatedTls() throws Exception {
        String oldMode = System.getProperty("chatapp.transport");
        SSLContext oldContext = SSLContext.getDefault();
        try (var listener = Transport.listen("localhost", 0, "tls", serverContext)) {
            System.setProperty("chatapp.transport", "tls"); SSLContext.setDefault(trusted);
            var serving = CompletableFuture.runAsync(() -> {
                try (var server = new com.chatapp.server.ChatServer(listener, new com.chatapp.server.MessageRouter())) {
                    server.serve();
                } catch (Exception e) { throw new CompletionException(e); }
            });
            try (var client = new ChatClient("localhost", listener.getLocalPort(), TIMEOUT)) {
                assertEquals("credential-test-marker", client.request("ECHO", Protocol.object().put("text", "credential-test-marker"), TIMEOUT)
                    .get(5, TimeUnit.SECONDS).at("/result/text").asText());
            }
            listener.close();
            serving.get(5, TimeUnit.SECONDS);
        } finally { SSLContext.setDefault(oldContext); restore(oldMode); }
    }

    @Test void wrongHostAndUntrustedCertificateFailBeforeAnyPacket() throws Exception {
        for (boolean wrongHost : new boolean[]{true, false}) {
            try (var listener = Transport.listen("127.0.0.1", 0, "tls", serverContext)) {
                var serving = CompletableFuture.runAsync(() -> {
                    try (var peer = (SSLSocket) listener.accept()) {
                        peer.setSoTimeout(3000);
                        assertThrows(IOException.class, peer::startHandshake);
                    } catch (Exception e) { throw new CompletionException(e); }
                });
                assertThrows(IOException.class, () -> Transport.connect(wrongHost ? "127.0.0.1" : "localhost",
                    listener.getLocalPort(), TIMEOUT, "tls", wrongHost ? trusted : untrusted));
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test void tlsHandshakeTimeoutDoesNotFallBackToPlaintext() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var serving = CompletableFuture.runAsync(() -> {
                try (var peer = listener.accept()) {
                    peer.setSoTimeout(3000);
                    assertEquals(22, peer.getInputStream().read()); // TLS handshake record, never JSON.
                    while (peer.getInputStream().read() != -1) { }
                } catch (IOException e) { throw new CompletionException(e); }
            });
            assertThrows(IOException.class, () -> Transport.connect("localhost", listener.getLocalPort(), Duration.ofMillis(200), "tls", trusted));
            serving.get(5, TimeUnit.SECONDS);
        }
    }

    @Test void publicListenerUsesLoopbackPolicy() throws Exception {
        String old = System.getProperty("chatapp.transport");
        try {
            System.setProperty("chatapp.transport", "loopback");
            try (var listener = Transport.listen("127.0.0.1", 0)) { assertTrue(listener.isBound()); }
        } finally { restore(old); }
    }

    static void restore(String value) {
        if (value == null) System.clearProperty("chatapp.transport"); else System.setProperty("chatapp.transport", value);
    }
}
