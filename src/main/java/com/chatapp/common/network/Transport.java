package com.chatapp.common.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** TLS with server identity verification; plaintext is restricted to loopback. */
public final class Transport {
    private Transport() { }

    static String mode() throws IOException {
        String value = System.getProperty("chatapp.transport",
            System.getenv().getOrDefault("CHATAPP_TRANSPORT", "loopback"));
        if (!value.equals("loopback") && !value.equals("tls"))
            throw new IOException("Transport must be loopback or tls");
        return value;
    }

    private static SSLContext context() throws IOException {
        try { return SSLContext.getDefault(); }
        catch (java.security.NoSuchAlgorithmException failure) {
            throw new IOException("TLS is unavailable", failure);
        }
    }

    public static Socket connect(String host, int port, Duration timeout) throws IOException {
        String mode = mode();
        return connect(host, port, timeout, mode, mode.equals("tls") ? context() : null);
    }

    static Socket connect(String host, int port, Duration timeout, String mode, SSLContext context) throws IOException {
        int millis = Math.toIntExact(timeout.toMillis());
        if (millis < 1) throw new IllegalArgumentException("Timeout must be positive");
        var endpoint = new InetSocketAddress(host, port);
        requireAllowed(endpoint, mode);
        Socket socket = new Socket();
        try {
            socket.connect(endpoint, millis);
            if (mode.equals("tls")) {
                socket = context.getSocketFactory().createSocket(socket, host, port, true);
                var tls = (SSLSocket) socket;
                var parameters = tls.getSSLParameters();
                parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(parameters);
                tls.setSoTimeout(millis);
                tls.startHandshake();
                tls.setSoTimeout(0);
            }
            return socket;
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
    }

    public static ServerSocket listen(String host, int port) throws IOException {
        String mode = mode();
        return listen(host, port, mode, mode.equals("tls") ? context() : null);
    }

    static ServerSocket listen(String host, int port, String mode, SSLContext context) throws IOException {
        var endpoint = new InetSocketAddress(host, port);
        requireAllowed(endpoint, mode);
        ServerSocket socket = mode.equals("tls") ? context.getServerSocketFactory().createServerSocket() : new ServerSocket();
        try {
            if (socket instanceof SSLServerSocket tls) tls.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            socket.bind(endpoint);
            return socket;
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
    }

    static void requireAllowed(InetSocketAddress endpoint, String mode) throws IOException {
        if (!mode.equals("loopback") && !mode.equals("tls")) throw new IOException("Invalid transport");
        if (endpoint.isUnresolved()) throw new IOException("Cannot resolve endpoint");
        if (mode.equals("loopback") && !endpoint.getAddress().isLoopbackAddress())
            throw new IOException("Plain TCP is restricted to loopback; configure TLS for network connections");
    }
}
