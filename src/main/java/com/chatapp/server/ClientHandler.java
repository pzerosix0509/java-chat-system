package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.net.Socket;

final class ClientHandler implements MessageRouter.Events {
    private final Socket socket;
    private final MessageRouter router;

    ClientHandler(Socket socket, MessageRouter router) {
        this.socket = socket;
        this.router = router;
    }

    void run() throws IOException {
        try { readRequests(); }
        finally { router.disconnected(this); }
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
            var response = router.route(request, this);
            try {
                send(response);
            } catch (Protocol.Failure oversized) {
                send(Protocol.error(response.path("requestId").textValue(), oversized));
            }
        }
    }

    private synchronized void send(ObjectNode packet) throws IOException {
        Protocol.write(socket.getOutputStream(), packet);
    }

    @Override public void send(String topic, ObjectNode payload) throws IOException {
        send(Protocol.event(topic, payload));
    }
}
