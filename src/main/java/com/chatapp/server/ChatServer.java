package com.chatapp.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChatServer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ChatServer.class);
    private final ServerSocket listener;
    private final MessageRouter router;
    private final Set<Socket> clients = new HashSet<>();
    private final ReentrantLock shutdownLock = new ReentrantLock();
    private boolean closed;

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
                if (client instanceof javax.net.ssl.SSLSocket tls) {
                    tls.setSoTimeout(10000);
                    tls.startHandshake();
                    tls.setSoTimeout(0);
                }
                new ClientHandler(client, router).run();
            } catch (IOException failure) {
                LOG.debug("Client disconnected ({})", failure.getClass().getSimpleName());
            } finally {
                synchronized (this) { clients.remove(client); }
            }
        });
    }

    @Override public void close() throws IOException {
        shutdownLock.lock();
        try {
            if (closed) return;
            try {
                listener.close();
            } finally {
                Set<Socket> connected;
                synchronized (this) { connected = Set.copyOf(clients); }
                for (Socket client : connected) {
                    try { client.close(); } catch (IOException ex) { LOG.debug("Closing client", ex); }
                }
                router.close();
            }
            closed = true;
        } finally {
            shutdownLock.unlock();
        }
    }
}
