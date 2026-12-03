package com.chatapp.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChatServer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ChatServer.class);
    private final ServerSocket listener;
    private final MessageRouter router;
    private final Set<Socket> clients = new HashSet<>();

    public ChatServer(ServerSocket listener, MessageRouter router) {
        this.listener = listener;
        this.router = router;
    }

    public void serve() throws IOException {
        try {
            while (!listener.isClosed()) start(listener.accept());
        } catch (SocketException failure) {
            if (!listener.isClosed()) throw failure;
        } finally {
            close();
        }
    }

    private synchronized void start(Socket client) throws IOException {
        if (listener.isClosed()) {
            client.close();
            return;
        }
        clients.add(client);
        Thread.startVirtualThread(() -> {
            try (client) {
                new ClientHandler(client, router).run();
            } catch (IOException failure) {
                LOG.debug("Client disconnected ({})", failure.getClass().getSimpleName());
            } finally {
                synchronized (this) { clients.remove(client); }
            }
        });
    }

    @Override public synchronized void close() throws IOException {
        try {
            listener.close();
        } finally {
            for (Socket client : clients) {
                try { client.close(); } catch (IOException ex) { LOG.debug("Closing client", ex); }
            }
            router.close();
        }
    }
}
