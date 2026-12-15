import com.chatapp.admin.service.AdminAuthService;
import com.chatapp.common.config.ConfigLoader;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

/** Run from the clean release directory against a disposable, seeded loopback server only. */
class SmokeRelease {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    static JsonNode call(ChatClient client, String type, ObjectNode payload) {
        return client.request(type, payload, TIMEOUT).join().required("result");
    }

    static long login(ChatClient client, String name) {
        return call(client, "AUTH_LOGIN", Protocol.object().put("identifier", name)
                .put("password", "DemoChat@2026").put("role", "USER")).required("userId").asLong();
    }

    static void exchange(ChatClient sender, ChatClient receiver, long conversation) throws Exception {
        var received = new CompletableFuture<JsonNode>();
        String id = UUID.randomUUID().toString();
        try (var subscription = receiver.onEvent(event -> {
            if ("CHAT_MESSAGE".equals(event.path("event").asText())
                    && id.equals(event.at("/payload/clientMessageId").asText())) received.complete(event.get("payload"));
        })) {
            var ack = call(sender, "CHAT_SEND", Protocol.object().put("conversationId", conversation)
                    .put("clientMessageId", id).put("text", "REL-01 " + id));
            if (!ack.equals(received.get(10, TimeUnit.SECONDS))) throw new AssertionError("Delivery mismatch");
            var rows = call(receiver, "CHAT_HISTORY", Protocol.object().put("conversationId", conversation))
                    .required("messages");
            if (!ack.equals(rows.get(rows.size() - 1))) throw new AssertionError("History mismatch");
            System.out.println("ACK/event/history match " + ack.required("messageId"));
        }
    }

    public static void main(String[] args) throws Exception {
        var endpoint = ConfigLoader.load().server();
        if (!java.net.InetAddress.getByName(endpoint.host()).isLoopbackAddress()
                || !Integer.toString(endpoint.port()).equals(System.getenv("REL_TEST_PORT")))
            throw new IllegalArgumentException("Expected explicit REL_TEST_PORT on loopback");
        var admin = new AdminAuthService();
        admin.authenticate("demo_admin", "DemoChat@2026").join();
        admin.logout().join();
        try (var a = new ChatClient(endpoint.host(), endpoint.port(), TIMEOUT);
             var b = new ChatClient(endpoint.host(), endpoint.port(), TIMEOUT)) {
            login(a, "demo_an");
            long peer = login(b, "demo_binh");
            long direct = call(a, "CHAT_OPEN", Protocol.object().put("userId", peer)).required("conversationId").asLong();
            exchange(a, b, direct);
            var group = Protocol.object().put("groupName", "REL-01 " + UUID.randomUUID().toString().substring(0, 8));
            group.putArray("memberUsernames").add("demo_binh");
            exchange(a, b, call(a, "GROUP_CREATE", group).required("conversationId").asLong());
            System.out.println("REL-01 Admin/User login, direct and group passed on " + endpoint.host() + ":" + endpoint.port());
        }
    }
}
