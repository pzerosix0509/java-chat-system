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
}
