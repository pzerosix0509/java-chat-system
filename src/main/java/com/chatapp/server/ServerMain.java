package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts the CORE-02 TCP listener on the configured endpoint. */
public final class ServerMain {
    private static final Logger LOG = LoggerFactory.getLogger(ServerMain.class);

    private ServerMain() {
    }

    public static void main(String[] args) throws IOException {
        AppConfig config = ConfigLoader.load();
        config.validateServer();
        try (ServerSocket listener = new ServerSocket()) {
            listener.bind(new InetSocketAddress(config.server().host(), config.server().port()));
            LOG.info("TCP server listening on {}", listener.getLocalSocketAddress());
            try (var server = new ChatServer(listener, new MessageRouter())) {
                Thread hook = new Thread(() -> {
                    try { server.close(); } catch (IOException ex) { LOG.warn("Socket shutdown failed", ex); }
                }, "chat-server-shutdown");
                Runtime.getRuntime().addShutdownHook(hook);
                try {
                    server.serve();
                } finally {
                    try { Runtime.getRuntime().removeShutdownHook(hook); }
                    catch (IllegalStateException ignored) { /* JVM shutdown already started. */ }
                }
            }
        }
    }
}
