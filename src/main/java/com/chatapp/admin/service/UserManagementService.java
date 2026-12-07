package com.chatapp.admin.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.time.*;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import com.chatapp.common.network.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.dto.UserRow.Status;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

public final class UserManagementService {

    public record UserLogin(
        LocalDateTime time,
        String device,
        String ipAddress,
        String result
    ) {
    }

    public record FriendEntry(
        UserRow user,
        LocalDate connectedSince,
        String relation
    ) {
    }

    private static final UserManagementService INSTANCE=new UserManagementService();
    private final ObservableList<UserRow> users=FXCollections.observableArrayList();
    private volatile HeartbeatTask transport;
    private int generation;

    public static UserManagementService getInstance(){return INSTANCE;}
    public ObservableList<UserRow> getUsers(){return users;}

    public boolean isConnected() { return transport != null; }

    public void attach(HeartbeatTask next){
        transport=next;
        Platform.runLater(()->{
            users.clear();
            if(next!=null && transport==next) reload();
        });
    }

    public void request(String action,ObjectNode payload,Consumer<JsonNode> success){
        request(action, payload, success, message -> new Alert(Alert.AlertType.ERROR, message).show());
    }

    private void request(String action, ObjectNode payload, Consumer<JsonNode> success, Consumer<String> failed) {
        var socket = transport;
        if (socket == null) {
            failed.accept("Phiên quản trị không còn hiệu lực.");
            return;
        }
        socket.request("ADMIN_"+action,payload).whenCompleteAsync((packet,error)->{
            if(socket!=transport) return;
            if(error!=null){
                while(error.getCause()!=null && !(error instanceof Protocol.Failure)) error=error.getCause();
                failed.accept(error instanceof Protocol.Failure ? error.getMessage() :
                    "Mất kết nối hoặc hết thời gian chờ. Hãy tải lại để kiểm tra kết quả.");
                return;
            }
            success.accept(packet.path("result"));
        },Platform::runLater);
    }

    private void pages(String action,ObjectNode p,int size,List<JsonNode> all,Consumer<List<JsonNode>> done){
        request(action,p.put("offset",all.size()),result->{
            var items=result.path("items");
            items.forEach(all::add);
            if(items.size()==size) pages(action,p,size,all,done);
            else done.accept(all);
        });
    }

    public void reload(){
        if (!isConnected()) return;
        int version=++generation;
        pages("LIST_USERS",Protocol.object(),DomainRequest.ADMIN_PAGE_SIZE,new ArrayList<>(),items->{
            if(version==generation) users.setAll(items.stream().map(UserManagementService::row).toList());
        });
    }

    public void listUsers(ObjectNode filters, Consumer<List<UserRow>> done) {
        pages("LIST_USERS", filters, DomainRequest.ADMIN_PAGE_SIZE, new ArrayList<>(), items ->
            done.accept(items.stream().map(UserManagementService::row)
                .filter(user -> user.getStatus() != Status.DELETED).toList()));
    }

    public static LocalDateTime time(JsonNode n){
        return n.isTextual()?OffsetDateTime.parse(n.asText()).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime():null;
    }
    private static final Map<String,String> genders=Map.of("MALE","Nam","FEMALE","Nữ","OTHER","Khác","PREFER_NOT_TO_SAY","Không tiết lộ");

    private static UserRow row(JsonNode n){
        var u=new UserRow(n.path("user_id").asLong(),n.path("username").asText(),n.path("full_name").asText(),
            n.path("address").asText(""),n.path("birth_date").isTextual()?LocalDate.parse(n.get("birth_date").asText()):null,
            genders.get(n.path("gender").asText()),n.path("email").asText(),time(n.path("created_at")),Status.valueOf(n.path("status").asText()));
        u.setLockedUntil(time(n.path("locked_until")));
        u.setLockReason(n.path("moderation_reason").asText(""));
        return u;
    }
    public static ObjectNode target(UserRow u){return Protocol.object().put("userId",u.getId());}
    public static ObjectNode form(UserRow u){
        String gender=genders.entrySet().stream().filter(e->e.getValue().equals(u.getGender())).findFirst().orElseThrow().getKey();
        return Protocol.object().put("username",u.getUsername()).put("fullName",u.getFullName()).put("address",u.getAddress())
            .put("birthDate",u.getBirthDate()==null?null:u.getBirthDate().toString()).put("gender",gender).put("email",u.getEmail());
    }
    public void save(String action,ObjectNode p,Consumer<UserRow> done){
        request(action,p,n->{reload();done.accept(row(n));});
    }
    public void save(String action, ObjectNode payload, Consumer<UserRow> done, Consumer<String> failed) {
        request(action, payload, result -> {
            reload();
            done.accept(row(result));
        }, failed);
    }

    public void lockUser(UserRow u,LocalDateTime until,String reason,Consumer<UserRow> done){
        save("LOCK_USER",target(u).put("reason",reason).put("until",until==null?null:until.atZone(ZoneId.systemDefault()).toInstant().toString()),done);
    }
    public void history(UserRow u,Consumer<List<UserLogin>> done){
        pages("LOGIN_HISTORY",target(u),DomainRequest.ADMIN_PAGE_SIZE,new ArrayList<>(),items->done.accept(items.stream().map(n->
            new UserLogin(time(n.path("occurred_at")),n.path("user_agent").asText("—"),n.path("ip_address").asText("—"),label(n))).toList()));
    }
    public static String label(JsonNode n){
        return switch(n.path("login_status").asText()){
            case "SUCCESS" -> "Thành công";
            case "LOCKED" -> "Đã khóa";
            default -> "Thất bại";
        };
    }
    public void friends(UserRow u,Consumer<List<FriendEntry>> done){
        pages("LIST_FRIENDS",target(u),DomainRequest.ADMIN_PAGE_SIZE,new ArrayList<>(),items->done.accept(items.stream().map(n->
            new FriendEntry(row(n),time(n.path("connected")).toLocalDate(),"Bạn bè")).toList()));
    }
}