package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DirectMessageValidationTest {
    @Test void contentAndKeyBoundaries() {
        ChatService.validateMessage("a", "a");
        ChatService.validateMessage("a".repeat(128), "あ".repeat(4000));
        for (String id : new String[]{null,"","a b","a".repeat(129),"bad/key"})
            assertThrows(IllegalArgumentException.class, () -> ChatService.validateMessage(id,"hello"));
        for (String text : new String[]{null,""," \n", "x".repeat(4001),"a\0b"})
            assertThrows(IllegalArgumentException.class, () -> ChatService.validateMessage("id",text));
    }
    @Test void serviceRejectsInvalidPageBeforeOpeningTransaction() {
        var service = new ChatService(null);
        for (int limit : new int[]{0,101}) {
            assertThrows(IllegalArgumentException.class,()->service.list(1,null,0,limit));
            assertThrows(IllegalArgumentException.class,()->service.history(1,null,1,null,limit,false));
        }
        assertThrows(IllegalArgumentException.class,()->service.list(1,null,-1,1));
        assertThrows(IllegalArgumentException.class,()->service.history(1,null,1,0L,1,false));
    }

    @Test void strictWireNumbersRejectCoercionsAndOverflow() throws Exception {
        assertEquals(20,DirectMessageHandler.limit(Protocol.object()));
        assertEquals(100,DirectMessageHandler.limit(Protocol.object().put("limit",100)));
        assertNull(DirectMessageHandler.cursor(Protocol.object(),"cursor"));
        assertNull(DirectMessageHandler.cursor(Protocol.object().putNull("cursor"),"cursor"));
        assertEquals(1L,DirectMessageHandler.cursor(Protocol.object().put("cursor",1),"cursor"));
        for (String value : new String[]{"0","-1","1.5","\"1\"","true","null","9223372036854775808"}) {
            var payload=(com.fasterxml.jackson.databind.node.ObjectNode) new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"id\":"+value+"}");
            assertThrows(Protocol.Failure.class,()->DirectMessageHandler.positive(payload,"id"));
        }
        assertThrows(Protocol.Failure.class,()->DirectMessageHandler.positive(Protocol.object(),"id"));
        assertThrows(Protocol.Failure.class,()->DirectMessageHandler.limit(Protocol.object().put("limit",101)));
        assertThrows(Protocol.Failure.class,()->DirectMessageHandler.limit(Protocol.object().put("limit",Long.MAX_VALUE)));
        assertThrows(Protocol.Failure.class,()->DirectMessageHandler.text(Protocol.object(),"text"));
        assertThrows(Protocol.Failure.class,()->DirectMessageHandler.text(Protocol.object().put("text",1),"text"));
        assertEquals(" hi ",DirectMessageHandler.text(Protocol.object().put("text"," hi "),"text"));
    }

    @Test void hideAndSearchValidateBoundariesBeforeDatabaseAccess() throws Exception {
        var service = new ChatService(null);
        for (var ids : java.util.List.of(java.util.List.<Long>of(), java.util.List.of(0L), java.util.List.of(-1L),
                java.util.Collections.nCopies(101,1L), java.util.Arrays.asList(1L,null))) {
            assertThrows(IllegalArgumentException.class, () -> service.hide(1,null,2,ids));
        }
        assertThrows(IllegalArgumentException.class, () -> service.hide(1,null,2,null));
        assertDoesNotThrow(() -> ChatService.validateIds(java.util.Collections.nCopies(100,1L)));
        for (String term : new String[]{null,"","  ","a".repeat(4001),"a\0b"})
            assertThrows(IllegalArgumentException.class, () -> service.search(1,null,null,term,null,20));
        assertDoesNotThrow(() -> ChatService.validateSearch("%_ ' Tiếng Việt",null,null,100));
        assertDoesNotThrow(() -> ChatService.validateSearch("a".repeat(4000),1L,1L,1));
        for (int limit : new int[]{0,101})
            assertThrows(IllegalArgumentException.class, () -> service.search(1,null,null,"x",null,limit));
        assertThrows(IllegalArgumentException.class, () -> service.search(1,null,0L,"x",null,20));
        assertThrows(IllegalArgumentException.class, () -> service.search(1,null,1L,"x",0L,20));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String value : new String[]{"null","{}","[]","[0]","[-1]","[1.5]","[true]","[null]","[\"1\"]","[9223372036854775808]"}) {
            var payload=Protocol.object(); payload.set("messageIds",mapper.readTree(value));
            assertThrows(Protocol.Failure.class, () -> DirectMessageHandler.messageIds(payload));
        }
        assertThrows(Protocol.Failure.class, () -> DirectMessageHandler.messageIds(Protocol.object()));
        var payload=Protocol.object(); payload.putArray("messageIds").add(1).add(2);
        assertEquals(java.util.List.of(1L,2L),DirectMessageHandler.messageIds(payload));
        for(int i=0;i<100;i++) payload.withArray("messageIds").add(1);
        assertThrows(Protocol.Failure.class, () -> DirectMessageHandler.messageIds(payload));
    }

    @Test void searchFrameRetainsPrefixAndContinuationCursor() {
        var rows = new java.util.ArrayList<com.chatapp.user.repository.MessageDao.Row>();
        for (int i=100;i>0;i--) rows.add(new com.chatapp.user.repository.MessageDao.Row(i,1,1,"key-"+i,"あ".repeat(4000),java.time.Instant.EPOCH));
        var packet = DirectMessageHandler.pagePacket(rows,true);
        var messages=packet.path("messages");
        assertTrue(messages.size()>0 && messages.size()<100);
        assertEquals(100,messages.get(0).path("messageId").asLong());
        assertEquals(messages.get(messages.size()-1).path("messageId").asLong(),packet.path("nextCursor").asLong());
        assertTrue(packet.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<Protocol.MAX_FRAME_BYTES);
    }

}
