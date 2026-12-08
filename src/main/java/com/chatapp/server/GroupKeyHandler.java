package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.MessageDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

public final class GroupKeyHandler {
    private final GroupKeyService keys;
    private final ServerSessionManager sessions;
    public GroupKeyHandler(GroupKeyService keys,ServerSessionManager sessions){this.keys=keys;this.sessions=sessions;}
    public void registerHandlers(MessageRouter router) {
        for(String type:List.of("KEY_REGISTER","KEY_GET_PUBLIC","KEY_STATE","KEY_GET","KEY_STAGE","GROUP_KEY_COMMIT","KEY_ALLOCATE_PREFIX","KEY_BACKUP_GET","KEY_BACKUP_PUT"))
            router.register(type,(payload,peer)->handle(router,type,payload,peer));
    }
    private ObjectNode handle(MessageRouter router,String type,ObjectNode p,MessageRouter.Events peer) throws Protocol.Failure {
        long actor=router.authenticatedUserId(peer);var session=sessions.boundSessionKey(actor,peer);
        try {
            if(type.equals("KEY_REGISTER"))return keys.register(actor,session,bytes(p,"publicKey",1024));
            if(type.equals("KEY_GET_PUBLIC"))return keys.ownIdentity(actor,session);
            if(type.equals("KEY_BACKUP_GET"))return keys.backup(actor,session,null,null,null);
            if(type.equals("KEY_BACKUP_PUT")){
                if(number(p,"formatVersion",false)!=1)throw new IllegalArgumentException("Invalid format");
                return keys.backup(actor,session,number(p,"revision",true),text(p,"fingerprint"),bytes(p,"blob",32000));
            }
            long group=number(p,"conversationId",false);
            if(type.equals("KEY_STATE"))return keys.state(actor,session,group,p.has("afterUserId")?number(p,"afterUserId",true):0);
            int version=Math.toIntExact(number(p,"keyVersion",true));
            if(type.equals("KEY_GET"))return keys.envelope(actor,session,group,version);
            if(type.equals("KEY_ALLOCATE_PREFIX"))return keys.prefix(actor,session,group,version);
            long revision=number(p,"membershipRevision",true);UUID operation=UUID.fromString(text(p,"operationId"));
            if(type.equals("KEY_STAGE")){
                var array=p.get("envelopes");if(array==null||!array.isArray()||array.size()>40)throw new IllegalArgumentException("Invalid batch");
                var rows=new ArrayList<GroupKeyService.Envelope>();
                for(var node:array){if(!(node instanceof ObjectNode row))throw new IllegalArgumentException("Invalid envelope");
                    rows.add(new GroupKeyService.Envelope(number(row,"userId",false),text(row,"fingerprint"),bytes(row,"wrappedKey",384)));}
                return keys.stage(actor,session,group,version,revision,operation,rows);
            }
            var result=keys.commit(actor,session,group,version,revision,operation);
            sessions.groupChanged(group,"KEY_CHANGED",actor);
            return result;
        } catch(MessageDao.Rejected e){throw new Protocol.Failure(e.code,"Không thể sử dụng khóa: "+e.code);}
        catch(IllegalArgumentException|ArithmeticException e){throw new Protocol.Failure("VALIDATION","Dữ liệu khóa không hợp lệ.");}
        catch(java.security.GeneralSecurityException e){throw new Protocol.Failure("VALIDATION","Public key không hợp lệ.");}
        catch(Exception e){org.slf4j.LoggerFactory.getLogger(getClass()).error("Group key operation failed ({})",e instanceof java.sql.SQLException sql?sql.getSQLState():"key store");throw new Protocol.Failure("DATABASE","Không thể cập nhật khóa.");}
    }
    static long number(ObjectNode p,String field,boolean zero) {
        var n=p.get(field);if(n==null||!n.isIntegralNumber()||!n.canConvertToLong()||n.longValue()<(zero?0:1))throw new IllegalArgumentException(field);return n.longValue();
    }
    static String text(ObjectNode p,String field){var n=p.get(field);if(n==null||!n.isTextual())throw new IllegalArgumentException(field);return n.textValue();}
    static byte[] bytes(ObjectNode p,String field,int max){String value=text(p,field);if(value.length()>((max+2)/3)*4)throw new IllegalArgumentException(field);byte[] bytes=Base64.getDecoder().decode(value);if(bytes.length==0||bytes.length>max)throw new IllegalArgumentException(field);return bytes;}
}
