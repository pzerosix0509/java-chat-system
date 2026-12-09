package com.chatapp.user.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ChatClientChatGatewayTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void ackKeepsClientIdForRetryAndUsesServerMessageId() throws Exception {
        JsonNode response = json("""
            {"version":1,"type":"RESPONSE","requestId":"r1","ok":true,
             "result":{"messageId":31,"clientMessageId":"c-1","createdAt":"2026-11-30T02:00:00Z"}}
            """);

        ChatGateway.SendAck ack = ChatClientChatGateway.parseAck(response, "c-1", "hello");

        assertEquals(31L, ack.messageId());
        assertEquals("c-1", ack.clientMessageId());
        assertEquals("hello", ack.text());
        assertEquals(Instant.parse("2026-11-30T02:00:00Z"), ack.createdAt());
        assertEquals(31L, ack.toMessage(42L, 1L).messageId());
        assertEquals(DeliveryState.SENT, ack.toMessage(42L, 1L).state());
    }

    @Test
    void ackWithoutExplicitClientIdFallsBackToTheSentId() throws Exception {
        JsonNode response = json("""
            {"version":1,"ok":true,"result":{"messageId":32}}
            """);

        ChatGateway.SendAck ack = ChatClientChatGateway.parseAck(response, "c-2", "hi");

        assertEquals("c-2", ack.clientMessageId());
        assertEquals(Instant.EPOCH, ack.createdAt());
    }

    @Test
    void ackWithoutMessageIdIsRejected() throws Exception {
        JsonNode response = json("{\"version\":1,\"ok\":true,\"result\":{}}");

        assertThrows(IllegalStateException.class,
            () -> ChatClientChatGateway.parseAck(response, "c-3", "hi"));
    }

    @Test
    void historyRowsKeepConversationAndDeliveryState() throws Exception {
        JsonNode response = json("""
            {"version":1,"ok":true,"result":{"messages":[
              {"messageId":10,"clientMessageId":"c-10","conversationId":42,
               "senderId":1,"text":"old","createdAt":"2026-11-30T01:00:00Z"},
              {"message":{"messageId":11,"senderId":2,"content":"newer","sentAt":"bad-date"}},
              {"messageId":12,"senderId":3,"senderUsername":"carol","ciphertext":"opaque"}
            ]}}
            """);

        List<ChatMessageView> page = ChatClientChatGateway.parseHistory(response, 42L);

        assertEquals(3, page.size());
        assertEquals("old", page.get(0).text());
        assertEquals("c-10", page.get(0).clientMessageId());
        assertEquals(42L, page.get(0).conversationId());
        assertEquals(DeliveryState.SENT, page.get(0).state());
        assertEquals(42L, page.get(1).conversationId(), "wrapped rows inherit conversation id");
        assertNull(page.get(1).clientMessageId());
        assertEquals(Instant.EPOCH, page.get(1).createdAt());
        assertTrue(page.get(1).readable());
        assertFalse(page.get(2).readable());
        assertEquals("carol", page.get(2).senderUsername());
    }

    @Test
    void malformedHistoryIsRejected() throws Exception {
        JsonNode response = json("{\"version\":1,\"ok\":true,\"result\":{}}");

        assertThrows(IllegalStateException.class,
            () -> ChatClientChatGateway.parseHistory(response, 42L));
    }

    @Test
    void eventPayloadIsParsedLikeAHistoryRow() throws Exception {
        JsonNode event = json("""
            {"version":1,"type":"EVENT","event":"CHAT_MESSAGE","payload":{
              "messageId":12,"conversationId":42,"senderId":9,"text":"pushed",
              "createdAt":"2026-11-30T03:00:00Z"}}
            """);

        ChatMessageView message = ChatClientChatGateway.parseMessage(event.path("payload"), 0L);

        assertEquals(12L, message.messageId());
        assertEquals(42L, message.conversationId());
        assertEquals("pushed", message.text());
        assertEquals(DeliveryState.SENT, message.state());
        assertTrue(message.sameMessage(message));
    }

    @Test void failuresHaveUsefulMessagesWithoutLeakingTransportDetails() {
        var remote=new com.chatapp.common.network.Protocol.Failure("FORBIDDEN","Không có quyền.");
        assertEquals("Không có quyền.",ChatClientChatGateway.failureMessage(new java.util.concurrent.CompletionException(remote)));
        assertEquals("Server không phản hồi kịp thời.",ChatClientChatGateway.failureMessage(new java.util.concurrent.TimeoutException()));
        assertEquals("Server không phản hồi kịp thời.",ChatClientChatGateway.failureMessage(new java.net.SocketTimeoutException()));
        assertEquals("Không thể kết nối đến server chat.",ChatClientChatGateway.failureMessage(new java.io.IOException("private endpoint")));
        assertEquals("Không thể kết nối đến server chat.",ChatClientChatGateway.failureMessage(new java.util.concurrent.CompletionException(null)));
    }

    @Test void missingSessionAndClosedGatewayCannotSendOrSubscribeToNetwork() throws Exception {
        com.chatapp.user.session.UserSession.instance().clear();
        var gateway=new ChatClientChatGateway();
        gateway.onReconnect(()->{throw new AssertionError();}).close();
        var first=gateway.onMessage(message->{throw new AssertionError();});
        gateway.onMessage(message->{throw new AssertionError();}).close();
        assertThrows(java.util.concurrent.CompletionException.class,()->gateway.send("id",1,"hello").join());
        first.close();gateway.close();gateway.close();
        assertThrows(java.util.concurrent.CompletionException.class,()->gateway.history(1,2L,20).join());
        assertThrows(java.util.concurrent.CompletionException.class,()->gateway.sync(1,null,20).join());
        assertNull(ChatClientChatGateway.parseMessage(com.chatapp.common.network.Protocol.object(),1).messageId());
    }

    private static JsonNode json(String body) throws Exception {
        return MAPPER.readTree(body);
    }
}
