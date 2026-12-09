# SEC-03 — Transport bảo vệ credential/session

Refs #31. JSON framing/version giữ nguyên. Khi chạy qua mạng, dùng TLS 1.2/1.3
với xác thực chứng chỉ và hostname server. Không fallback về plaintext.

## Chọn chế độ

- Mặc định `loopback`: client chỉ kết nối địa chỉ loopback; ServerMain chỉ bind
  loopback. Bind `0.0.0.0` hoặc kết nối LAN bằng plaintext sẽ báo lỗi trước khi
  gửi credential. Cấu hình `server.host=localhost` hiện tại tiếp tục hoạt động.
- Đặt biến môi trường `CHATAPP_TRANSPORT=tls` trong cả terminal server và client.
  Hoặc dùng JVM property `-Dchatapp.transport=tls` (ưu tiên hơn biến môi trường).
  Giá trị khác `tls`/`loopback` bị từ chối.
- JSSE dùng keystore server và truststore client. `server.host` phía client phải
  khớp DNS/IP trong Subject Alternative Name của chứng chỉ; không dùng trust-all.
- TLS handshake client dùng connect timeout; server giới hạn handshake 10 giây.
  Các kết nối test nội bộ dùng `ChatServer(ServerSocket, ...)` vẫn là hạ tầng
  injectable; entrypoint triển khai là ServerMain qua Transport.listen.

## Chứng chỉ và cấu hình máy chạy

1. Cấp chứng chỉ server có SAN đúng hostname triển khai (CA của nhóm hoặc CA
   tin cậy). Giữ private key trong PKCS12 riêng ngoài repository/gói client.
2. Import CA/chứng chỉ được xác minh vào truststore riêng của client. Phân phối
   qua kênh đã xác thực; không tự tin chứng chỉ nhận từ server lần đầu.
3. Server JVM cần `javax.net.ssl.keyStore`, `javax.net.ssl.keyStoreType=PKCS12`
   và `javax.net.ssl.keyStorePassword`. Client JVM cần `javax.net.ssl.trustStore`,
   `javax.net.ssl.trustStoreType=PKCS12`, `javax.net.ssl.trustStorePassword`.
4. Nạp các property vào JVM chạy ứng dụng (không chỉ JVM Maven khi JavaFX fork).
   Dùng Java argument file riêng được giới hạn quyền đọc. Ví dụ nội dung
   `server-tls.args` nằm ngoài repo:

```text
-Dchatapp.transport=tls
-Djavax.net.ssl.keyStore=C:/private/chat-server.p12
-Djavax.net.ssl.keyStoreType=PKCS12
-Djavax.net.ssl.keyStorePassword=<mat-khau-keystore>
-Dapp.config=C:/private/server.properties
```

Client dùng argument file tương tự với `trustStore*` và file config client.
Chèn `@C:/private/server-tls.args` ngay sau `java` trong lệnh launcher server;
chèn argument file client vào JVM launcher User/Admin tương ứng. Giữ classpath,
module-path và main class của launcher hiện hành. JavaFX Maven fork cần nhận
cùng các JVM options qua cấu hình launcher riêng.

Không đặt mật khẩu trong `JAVA_TOOL_OPTIONS`/`JDK_JAVA_OPTIONS`: JVM có thể echo
các options này ra console. Không commit argument file, keystore, truststore
private hay log chứa secret. Biến `CHATAPP_TRANSPORT` chỉ chứa tên chế độ.

## Kiểm chứng

`TransportTest` tạo chứng chỉ test tạm thời bằng keytool của JDK và chạy socket
TLS thật. Có ca thành công bằng ChatClient production, sai hostname, CA không
được tin cậy, handshake timeout, cấm bind wildcard plaintext và cấm client
plaintext ngoài loopback. Mỗi ca lỗi dừng trước khi gửi packet ứng dụng.
Chứng chỉ tạm này không phải chứng chỉ triển khai.

Trước RC, owner cần chạy User/Admin/server trên các máy thật với chứng chỉ triển
khai và lưu hostname, fingerprint công khai, build cùng kết quả; không lưu key
hoặc password. Kết quả automated local không thay chữ ký QA ba máy.
