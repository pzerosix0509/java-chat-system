package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;

final class ClientHandler implements MessageRouter.Events {
    private final Socket socket;
    private final MessageRouter router;
    private final AtomicBoolean llmInFlight = new AtomicBoolean();
    private Thread llmWorker;

    ClientHandler(Socket socket, MessageRouter router) {
        this.socket = socket;
        this.router = router;
    }

    void run() throws IOException {
        try { readRequests(); }
        finally {
            if (llmWorker != null) llmWorker.interrupt();
            router.disconnected(this);
        }
    }

    @Override public String remoteIp() { return socket.getInetAddress().getHostAddress(); }

    @Override public void disconnect() {
        try { socket.close(); } catch (IOException ignored) {}
    }

    private void readRequests() throws IOException {
        var input = new BufferedInputStream(socket.getInputStream());
        while (true) {
            ObjectNode request;
            try {
                request = Protocol.read(input);
            } catch (Protocol.Failure invalid) {
                send(Protocol.error(null, invalid));
                return;
            }
            if (request == null) return;
            switch (request.path("type").asText()) {
                case "LLM_REWRITE", "LLM_SUGGEST" -> dispatchLlm(request);
                case "AUTH_LOGIN", "AUTH_REGISTER", "AUTH_RESUME", "AUTH_LOGOUT" -> {
                    finishLlmBeforeSessionChange();
                    sendResponse(router.route(request, this));
                }
                default -> sendResponse(router.route(request, this));
            }
        }
    }

    private void finishLlmBeforeSessionChange() throws IOException {
        // A pending response belongs to the account that submitted the request.
        if (llmWorker == null) return;
        llmWorker.interrupt();
        try {
            llmWorker.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while changing the session.");
        } finally {
            llmWorker = null;
        }
    }

    private void dispatchLlm(ObjectNode request) throws IOException {
        if (!llmInFlight.compareAndSet(false, true)) {
            String id = request.path("requestId").textValue();
            sendResponse(Protocol.error(id != null && id.length() <= 128 ? id : null,
                    new Protocol.Failure("LLM_BUSY", "Đang có yêu cầu LLM. Vui lòng thử lại sau.")));
            return;
        }
        llmWorker = Thread.startVirtualThread(() -> {
            try {
                sendResponse(router.route(request, this));
            } catch (IOException failure) {
                disconnect();
            } finally {
                llmInFlight.set(false);
            }
        });
    }

    private void sendResponse(ObjectNode response) throws IOException {
        try {
            send(response);
        } catch (Protocol.Failure oversized) {
            send(Protocol.error(response.path("requestId").textValue(), oversized));
        }
    }

    private synchronized void send(ObjectNode packet) throws IOException {
        Protocol.write(socket.getOutputStream(), packet);
    }

    @Override public void send(String topic, ObjectNode payload) throws IOException {
        send(Protocol.event(topic, payload));
    }
}
