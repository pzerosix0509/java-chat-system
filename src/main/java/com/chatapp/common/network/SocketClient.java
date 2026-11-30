package com.chatapp.common.network;

import com.chatapp.common.config.ConfigLoader;
import java.time.Duration;

/** Runs PING and a Unicode ECHO over the same connection. */
public final class SocketClient {
    private SocketClient() {}

    public static void main(String[] args) throws Exception {
        var endpoint = ConfigLoader.load().server();
        var timeout = Duration.ofSeconds(5);
        try (var client = new ChatClient(endpoint.host(), endpoint.port(), timeout)) {
            System.out.println(client.request("PING", Protocol.object(), timeout).get());
            var payload = Protocol.object().put("text", "Chào Phú 👋\nDòng thứ hai").put("messageId", 17);
            var response = client.request("ECHO", payload, timeout).get();
            if (!payload.equals(response.get("result"))) throw new IllegalStateException("ECHO mismatch");
            System.out.println(response);
        }
    }
}
