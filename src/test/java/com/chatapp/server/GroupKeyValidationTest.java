package com.chatapp.server;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroupKeyValidationTest {
    private final GroupKeyService service=new GroupKeyService(null);
    private final UUID session=UUID.randomUUID(),operation=UUID.randomUUID();
    private GroupKeyService.Envelope envelope(long id,String fingerprint,int bytes) {return new GroupKeyService.Envelope(id,fingerprint,new byte[bytes]);}
    @Test void malformedStageRejectedBeforeAnyDatabaseWrite() {
        var good=envelope(1,"00".repeat(32),384);
        for(var rows:List.of(List.<GroupKeyService.Envelope>of(),Collections.nCopies(41,good),
            List.of(envelope(0,"00".repeat(32),384)),List.of(good,good),
            List.of(envelope(1,null,384)),List.of(envelope(1,"BAD",384)),List.of(envelope(1,"00".repeat(32),383))))
            assertThrows(IllegalArgumentException.class,()->service.stage(1,session,1,0,0,operation,rows));
    }
    @Test void malformedBackupsRejectedBeforeAnyDatabaseWrite() {
        assertThrows(IllegalArgumentException.class,()->service.backup(1,session,-1L,"x",new byte[1]));
        assertThrows(IllegalArgumentException.class,()->service.backup(1,session,0L,"x",null));
        assertThrows(IllegalArgumentException.class,()->service.backup(1,session,0L,"x",new byte[0]));
        assertThrows(IllegalArgumentException.class,()->service.backup(1,session,0L,"x",new byte[32001]));
    }
    @Test void packetNumbersAndBase64HaveStrictBounds() {
        var p=com.chatapp.common.network.Protocol.object();
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.number(p,"x",true));
        for(var value:List.of("-1","1.5","\"1\"","9223372036854775808")) {
            var node=assertDoesNotThrow(()->(com.fasterxml.jackson.databind.node.ObjectNode)new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"x\":"+value+"}"));
            assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.number(node,"x",false));
        }
        assertEquals(0,GroupKeyHandler.number(p.put("x",0),"x",true));
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.number(p,"x",false));
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.text(p,"x"));
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.bytes(p.put("x",""),"x",12));
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.bytes(p.put("x","a".repeat(100)),"x",12));
        assertThrows(IllegalArgumentException.class,()->GroupKeyHandler.bytes(p.put("x",Base64.getEncoder().encodeToString(new byte[13])),"x",12));
    }
}
