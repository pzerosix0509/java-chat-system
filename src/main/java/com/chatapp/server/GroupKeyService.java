package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.RsaUtil;
import com.chatapp.user.repository.MessageDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.*;

/** Server only handles public keys, wrapped group keys and opaque backup bytes. */
public final class GroupKeyService {
    private final DbUtil database;
    public GroupKeyService(DbUtil database){this.database=database;}
    private static MessageDao.Rejected reject(String code){return new MessageDao.Rejected(code);}
    static void authenticated(Connection c,long actor,UUID session) throws SQLException {
        try(var q=c.prepareStatement("""
            SELECT 1 FROM users u JOIN user_sessions s ON s.user_id=u.user_id
            WHERE u.user_id=? AND u.status='ACTIVE' AND s.session_id=? AND s.login_role='USER'
              AND s.ended_at IS NULL AND s.started_at>statement_timestamp()-interval '12 hours'
              AND EXISTS (SELECT 1 FROM user_roles ur JOIN roles r USING(role_id) WHERE ur.user_id=u.user_id AND r.role_code='USER')
            FOR SHARE OF u,s
            """)) {
            q.setLong(1,actor);q.setObject(2,session);try(var r=q.executeQuery()){if(!r.next())throw reject("INVALID_SESSION");}
        }
    }
    public record State(boolean encrypted,int version,boolean pending,long revision) {}
    public static State lock(Connection c,long group) throws SQLException {
        try(var q=c.prepareStatement("SELECT encryption_enabled,current_key_version,rotation_pending,membership_revision FROM chat_groups WHERE conversation_id=? FOR UPDATE")) {
            q.setLong(1,group);try(var r=q.executeQuery()){if(!r.next())throw reject("FORBIDDEN");return new State(r.getBoolean(1),r.getInt(2),r.getBoolean(3),r.getLong(4));}
        }
    }
    static void member(Connection c,long actor,long group,boolean admin) throws SQLException {
        try(var q=c.prepareStatement("SELECT member_role FROM conversation_members WHERE conversation_id=? AND user_id=? AND left_at IS NULL FOR UPDATE")) {
            q.setLong(1,group);q.setLong(2,actor);try(var r=q.executeQuery()){if(!r.next() || (admin && !"ADMIN".equals(r.getString(1))))throw reject("FORBIDDEN");}
        }
    }
    public static void membershipChanged(Connection c,long group) throws SQLException {
        try(var q=c.prepareStatement("UPDATE chat_groups SET membership_revision=membership_revision+1,rotation_pending=encryption_enabled WHERE conversation_id=?")){
            q.setLong(1,group);q.executeUpdate();
        }
    }
    public ObjectNode register(long actor,UUID session,byte[] der) throws Exception {
        var key=RsaUtil.decode(der);String fingerprint=RsaUtil.fingerprint(key);
        return database.inTransaction(c->{
            // Lock identity before testing it; registrations cannot replace an existing key.
            try(var q=c.prepareStatement("SELECT public_key FROM users WHERE user_id=? FOR UPDATE")){
                q.setLong(1,actor);try(var r=q.executeQuery()){
                    if(!r.next())throw reject("FORBIDDEN");byte[] old=r.getBytes(1);
                    if(old!=null && !Arrays.equals(old,der))throw reject("IDENTITY_CHANGED");
                }
            }
            authenticated(c,actor,session);
            try(var q=c.prepareStatement("UPDATE users SET public_key=?,public_key_algorithm='RSA-3072' WHERE user_id=?")){
                q.setBytes(1,der);q.setLong(2,actor);q.executeUpdate();
            }
            return Protocol.object().put("fingerprint",fingerprint);
        });
    }
    public ObjectNode ownIdentity(long actor,UUID session) throws SQLException {
        return database.inTransaction(c->{authenticated(c,actor,session);return publicIdentity(c,actor);});
    }
    static ObjectNode publicIdentity(Connection c,long user) throws SQLException {
        try(var q=c.prepareStatement("SELECT public_key FROM users WHERE user_id=?")){
            q.setLong(1,user);try(var r=q.executeQuery()){
                if(!r.next())throw reject("FORBIDDEN");byte[] der=r.getBytes(1);
                var result=Protocol.object().put("userId",user);
                if(der==null)return result.putNull("publicKey");
                try{return result.put("publicKey",Base64.getEncoder().encodeToString(der)).put("fingerprint",RsaUtil.fingerprint(RsaUtil.decode(der)));}
                catch(java.security.GeneralSecurityException e){throw reject("INVALID_IDENTITY");}
            }
        }
    }
    public ObjectNode state(long actor,UUID session,long group,long after) throws SQLException {
        return database.inTransaction(c->{
            var state=lock(c,group);authenticated(c,actor,session);member(c,actor,group,false);
            var result=Protocol.object().put("encrypted",state.encrypted()).put("keyVersion",state.version())
                    .put("rotationPending",state.pending()).put("membershipRevision",state.revision());
            var rows=result.putArray("members");
            try(var q=c.prepareStatement("SELECT user_id,member_role FROM conversation_members WHERE conversation_id=? AND left_at IS NULL AND user_id>? ORDER BY user_id LIMIT 40")){
                q.setLong(1,group);q.setLong(2,after);try(var r=q.executeQuery()){while(r.next())rows.add(publicIdentity(c,r.getLong(1)).put("role",r.getString(2)));}
            }
            return result;
        });
    }
    public ObjectNode envelope(long actor,UUID session,long group,int version) throws SQLException {
        return database.inTransaction(c->{
            lock(c,group);authenticated(c,actor,session);member(c,actor,group,false);
            try(var q=c.prepareStatement("SELECT encrypted_key,key_algorithm FROM conversation_key_envelopes WHERE conversation_id=? AND user_id=? AND key_version=?")){
                q.setLong(1,group);q.setLong(2,actor);q.setInt(3,version);try(var r=q.executeQuery()){
                    if(!r.next())throw reject("FORBIDDEN");return Protocol.object().put("keyVersion",version).put("algorithm",r.getString(2)).put("wrappedKey",Base64.getEncoder().encodeToString(r.getBytes(1)));
                }
            }
        });
    }
    public record Envelope(long userId,String fingerprint,byte[] wrappedKey) {}
    public ObjectNode stage(long actor,UUID session,long group,int version,long revision,UUID operation,List<Envelope> envelopes) throws SQLException {
        if(envelopes.isEmpty()||envelopes.size()>40)throw new IllegalArgumentException("Invalid envelope batch");
        var seen=new HashSet<Long>();
        for(var e:envelopes)if(e.userId()<=0||!seen.add(e.userId())||e.fingerprint()==null||!e.fingerprint().matches("[0-9a-f]{64}")||e.wrappedKey().length!=384)throw new IllegalArgumentException("Invalid envelope");
        return database.inTransaction(c->{
            var current=lock(c,group);authenticated(c,actor,session);member(c,actor,group,true);
            expected(current,version,revision);
            try(var q=c.prepareStatement("DELETE FROM group_key_staging WHERE conversation_id=? AND created_at<clock_timestamp()-interval '10 minutes'")){q.setLong(1,group);q.executeUpdate();}
            for(var e:envelopes){
                member(c,e.userId(),group,false);
                if(!e.fingerprint().equals(publicIdentity(c,e.userId()).path("fingerprint").asText()))throw reject("IDENTITY_CHANGED");
                try(var q=c.prepareStatement("""
                    INSERT INTO group_key_staging(conversation_id,operation_id,actor_id,expected_version,expected_revision,user_id,fingerprint,wrapped_key)
                    VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """)){
                    q.setLong(1,group);q.setObject(2,operation);q.setLong(3,actor);q.setInt(4,version);q.setLong(5,revision);q.setLong(6,e.userId());q.setString(7,e.fingerprint());q.setBytes(8,e.wrappedKey());q.executeUpdate();
                }
                try(var q=c.prepareStatement("SELECT actor_id,expected_version,expected_revision,fingerprint,wrapped_key FROM group_key_staging WHERE conversation_id=? AND operation_id=? AND user_id=?")){
                    q.setLong(1,group);q.setObject(2,operation);q.setLong(3,e.userId());try(var r=q.executeQuery()){
                        if(!r.next()||r.getLong(1)!=actor||r.getInt(2)!=version||r.getLong(3)!=revision||!r.getString(4).equals(e.fingerprint())||!Arrays.equals(r.getBytes(5),e.wrappedKey()))throw reject("STAGING_CONFLICT");
                    }
                }
            }
            return Protocol.object().put("ok",true);
        });
    }
    private static void expected(State state,int version,long revision) throws SQLException {
        if(!state.encrypted())throw reject("NOT_ENCRYPTED");
        if(state.version()!=version||state.revision()!=revision)throw reject("STALE_VERSION");
        if(version==Integer.MAX_VALUE)throw reject("KEY_VERSION_EXHAUSTED");
    }
    public ObjectNode commit(long actor,UUID session,long group,int version,long revision,UUID operation) throws SQLException {
        return database.inTransaction(c->{
            var state=lock(c,group);authenticated(c,actor,session);member(c,actor,group,true);expected(state,version,revision);
            var staged=new HashMap<Long,Envelope>();
            try(var q=c.prepareStatement("SELECT user_id,fingerprint,wrapped_key,actor_id,expected_version,expected_revision FROM group_key_staging WHERE conversation_id=? AND operation_id=? AND created_at>clock_timestamp()-interval '10 minutes'")){
                q.setLong(1,group);q.setObject(2,operation);try(var r=q.executeQuery()){while(r.next()){
                    if(r.getLong(4)!=actor||r.getInt(5)!=version||r.getLong(6)!=revision)throw reject("STAGING_CONFLICT");
                    staged.put(r.getLong(1),new Envelope(r.getLong(1),r.getString(2),r.getBytes(3)));
                }}
            }
            var members=new MessageDao().activeGroupMembers(c,group);
            if(!staged.keySet().equals(new HashSet<>(members)))throw reject("INVALID_RECIPIENTS");
            for(var e:staged.values()){
                if(!e.fingerprint().equals(publicIdentity(c,e.userId()).path("fingerprint").asText()))throw reject("IDENTITY_CHANGED");
                try(var q=c.prepareStatement("INSERT INTO conversation_key_envelopes(conversation_id,user_id,key_version,key_algorithm,encrypted_key) VALUES (?,?,?,?,?)")){
                    q.setLong(1,group);q.setLong(2,e.userId());q.setInt(3,version+1);q.setString(4,RsaUtil.ALGORITHM);q.setBytes(5,e.wrappedKey());q.executeUpdate();
                }
            }
            try(var q=c.prepareStatement("UPDATE chat_groups SET current_key_version=?,rotation_pending=FALSE WHERE conversation_id=?")){q.setInt(1,version+1);q.setLong(2,group);q.executeUpdate();}
            try(var q=c.prepareStatement("DELETE FROM group_key_staging WHERE conversation_id=?")){q.setLong(1,group);q.executeUpdate();}
            return Protocol.object().put("keyVersion",version+1);
        });
    }
    public ObjectNode prefix(long actor,UUID session,long group,int version) throws SQLException {
        return database.inTransaction(c->{
            var state=lock(c,group);authenticated(c,actor,session);member(c,actor,group,false);
            if(!state.encrypted()||state.version()!=version)throw reject("STALE_VERSION");if(state.pending())throw reject("ROTATION_PENDING");
            long prefix;
            try(var q=c.prepareStatement("SELECT coalesce(max(prefix),-1)+1 FROM group_nonce_prefixes WHERE conversation_id=? AND key_version=?")){
                q.setLong(1,group);q.setInt(2,version);try(var r=q.executeQuery()){r.next();prefix=r.getLong(1);}
            }
            if(prefix>0xffffffffL)throw reject("NONCE_EXHAUSTED");
            try(var q=c.prepareStatement("INSERT INTO group_nonce_prefixes(conversation_id,key_version,prefix,user_id) VALUES (?,?,?,?)")){
                q.setLong(1,group);q.setInt(2,version);q.setLong(3,prefix);q.setLong(4,actor);q.executeUpdate();
            }
            return Protocol.object().put("prefix",prefix);
        });
    }
    public ObjectNode backup(long actor,UUID session,Long revision,String fingerprint,byte[] bytes) throws SQLException {
        if(revision!=null && (revision<0||bytes==null||bytes.length==0||bytes.length>32000))throw new IllegalArgumentException("Invalid backup");
        return database.inTransaction(c->{
            // Serialize first insertion and subsequent compare-and-swap on the account row.
            try(var q=c.prepareStatement("SELECT user_id FROM users WHERE user_id=? FOR UPDATE")){q.setLong(1,actor);q.executeQuery().close();}
            authenticated(c,actor,session);
            long current=0;ObjectNode result=Protocol.object().put("revision",0);
            try(var q=c.prepareStatement("SELECT revision,fingerprint,blob FROM identity_backups WHERE user_id=?")){
                q.setLong(1,actor);try(var r=q.executeQuery()){if(r.next()){current=r.getLong(1);result.put("revision",current).put("fingerprint",r.getString(2)).put("blob",Base64.getEncoder().encodeToString(r.getBytes(3))).put("formatVersion",1);}}
            }
            if(revision==null)return result;
            if(current!=revision)throw reject("STALE_REVISION");
            if(!Objects.equals(fingerprint,publicIdentity(c,actor).path("fingerprint").asText()))throw reject("IDENTITY_CHANGED");
            try(var q=c.prepareStatement("INSERT INTO identity_backups(user_id,fingerprint,format_version,blob,revision) VALUES (?,?,1,?,?) ON CONFLICT(user_id) DO UPDATE SET fingerprint=EXCLUDED.fingerprint,blob=EXCLUDED.blob,revision=EXCLUDED.revision")){
                q.setLong(1,actor);q.setString(2,fingerprint);q.setBytes(3,bytes);q.setLong(4,current+1);q.executeUpdate();
            }
            return Protocol.object().put("revision",current+1);
        });
    }
}
