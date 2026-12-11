package com.chatapp.user.chat;

import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.KeyManager;
import com.chatapp.user.component.UserDialogs;
import com.chatapp.user.session.UserSession;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.control.*;

/** Local identity enrollment/unlock/recovery. Secrets never enter a protocol payload. */
public final class CryptoUi {
    private CryptoUi(){}
    public static CompletableFuture<GroupCryptoClient> unlock() {
        var session=UserSession.instance();
        if(session.crypto()!=null)return CompletableFuture.completedFuture(session.crypto());
        var result=new CompletableFuture<GroupCryptoClient>();
        var wire=session.transport();
        if(wire==null)return CompletableFuture.failedFuture(new IllegalStateException("Chưa đăng nhập."));
        long actor=session.current().orElseThrow().userId();
        Path directory=Path.of(System.getProperty("user.home"),".chatapp","keys",wire.identityScope(),Long.toString(actor));
        Path file=directory.resolve("identity.p12");
        wire.request("KEY_GET_PUBLIC",Protocol.object()).whenCompleteAsync((reply,error)-> {
            if(error!=null){result.completeExceptionally(error);return;}
            var registered=reply.path("result");
            boolean recovering=!Files.exists(file) && registered.hasNonNull("publicKey");
            char[] password=secret(Files.exists(file)?"Mở khóa danh tính":"Tạo mật khẩu kho khóa (ít nhất 12 ký tự)");
            if(password==null){result.completeExceptionally(new CancellationException("Đã hủy mở khóa."));return;}
            char[] recovery=recovering?secret("Nhập mã khôi phục đã lưu; không tạo danh tính thay thế"):null;
            if(recovering && recovery==null){Arrays.fill(password,(char)0);result.completeExceptionally(new CancellationException());return;}
            CompletableFuture.supplyAsync(()-> {
                KeyManager identity=null;
                try {
                    if(Files.exists(file))identity=KeyManager.open(file,password);
                    else if(recovering) {
                        var backup=wire.request("KEY_BACKUP_GET",Protocol.object()).join().path("result");
                        if(backup.path("formatVersion").asInt()!=1)throw new IllegalStateException("Không có bản sao lưu tương thích.");
                        identity=KeyManager.restore(file,Base64.getDecoder().decode(backup.path("blob").asText()),recovery,password,registered.path("fingerprint").asText());
                    } else identity=KeyManager.create(file,password);
                    var client=new GroupCryptoClient(wire,actor,identity,directory.resolve("trusted.properties"));
                    try{client.register().join();return client;}catch(Exception e){client.close();throw e;}
                }catch(Exception e){if(identity!=null)identity.close();throw new CompletionException(e);}
                finally{Arrays.fill(password,(char)0);if(recovery!=null)Arrays.fill(recovery,(char)0);}
            }).whenCompleteAsync((client,failure)-> {
                if(failure!=null){result.completeExceptionally(failure);return;}
                if(session.transport()!=wire){client.close();result.completeExceptionally(new CancellationException("Phiên đã thay đổi."));return;}
                session.crypto(client);result.complete(client);
            },Platform::runLater);
        },Platform::runLater);
        return result;
    }
    private static char[] secret(String title) {
        var dialog=new Dialog<char[]>();dialog.setTitle(title);
        var field=new PasswordField();field.setPromptText(title);
        dialog.getDialogPane().setContent(field);dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK,ButtonType.CANCEL);
        UserDialogs.style(dialog);
        dialog.setResultConverter(button->button==ButtonType.OK?field.getText().toCharArray():null);
        return dialog.showAndWait().orElse(null);
    }
    public static void setup(Label status) {
        status.setText("Đang mở khóa danh tính…");
        unlock().whenCompleteAsync((client,error)-> {
            if(error!=null){status.setText(message(error));return;}
            try{status.setText("Đã mở khóa. Fingerprint: "+client.fingerprint());}catch(Exception e){status.setText(message(e));}
        },Platform::runLater);
    }
    public static void backup(Label status) {
        unlock().thenCompose(GroupCryptoClient::backup).whenCompleteAsync((code,error)-> {
            if(error!=null){status.setText(message(error));return;}
            var text=new TextArea(new String(code));text.setEditable(false);text.setWrapText(true);
            var dialog=new Alert(Alert.AlertType.INFORMATION);dialog.setTitle("Lưu mã khôi phục ở nơi riêng");
            dialog.setHeaderText("Mã này mở được khóa riêng. Server không lưu mã. Bản sao lưu mới thay thế bản cũ.");
            dialog.getDialogPane().setContent(text);
            UserDialogs.style(dialog);
            dialog.showAndWait();text.clear();Arrays.fill(code,(char)0);
            status.setText("Đã sao lưu danh tính.");
        },Platform::runLater);
    }
    public static String message(Throwable error) {
        while(error instanceof CompletionException && error.getCause()!=null)error=error.getCause();
        return "Không thể sử dụng khóa: "+(error.getMessage()==null?error.getClass().getSimpleName():error.getMessage());
    }
}
