# Chat System · Bản chạy thử REL-01

Dùng Java 21 cùng hệ điều hành và kiến trúc ghi trong VERSION.txt. Giải nén cả ZIP vào thư mục mới. Ba JAR khởi động dùng chung lib/ (mã ứng dụng, tài nguyên, JavaFX và thư viện native). Giữ nguyên thư mục này bên cạnh các JAR. Không cần IDE hay Maven trên máy demo.

## Chuẩn bị server

1. Dùng PostgreSQL 17, tạo một DB trống dành cho demo. Từ bộ mã nguồn cùng commit, xem script/README.md và chạy `psql -U chat_app -d chat_app_db -f script/install.sql` từ gốc repo. Thay tên tài khoản và DB cho phù hợp. Dữ liệu mẫu chỉ dùng để demo.
2. Trong thư mục giải nén, sao chép server.example.properties thành server.local.properties. Sửa db.url, db.username và db.password, hoặc đặt CHATAPP_DB_PASSWORD riêng trong terminal server. Chỉ giữ tài khoản PostgreSQL, SMTP, khóa OTP, API key và .env trên máy server. Không gửi lại thư mục đã điền mật khẩu. Mail và LLM mặc định tắt.
3. Trong config.properties đặt server.host và server.port khớp server. Mặc định localhost và 8888. Dùng loopback cho demo một máy. Kết nối qua mạng yêu cầu TLS và chứng thư theo tài liệu SEC-03 trong repo.
4. Mở từng terminal tại thư mục giải nén, chạy server trước rồi mở hai ứng dụng. Trên Windows có thể dùng run-server.bat, run-admin.bat và run-user.bat.

```sh
java -Dapp.config=server.local.properties -jar server.jar
java -jar admin.jar
java -jar user.jar
```

Windows App Control có thể chặn glass.dll của bản OpenJFX thông thường. Dùng JDK 21 có JavaFX được ký (đã thử Zulu FX 21 x64). Trong PowerShell, thay đường dẫn ví dụ bằng đường dẫn cài đặt thật và chạy như sau. Các script .bat đọc CHATAPP_JAVA từ cùng terminal.

```powershell
$env:CHATAPP_JAVA = 'C:\Java\zulu21-fx\bin\java.exe'
.\run-admin.bat
# Tại terminal khác cũng đặt CHATAPP_JAVA, rồi chạy .\run-user.bat
```

## Kiểm tra TC-QAREL-001

- Chạy từng JAR client với tham số `--smoke` để nạp FXML đăng nhập, in “login ready” và tự thoát. Bỏ tham số này để sử dụng.
- Đăng nhập Admin và hai User bằng các tài khoản demo trong script/README.md. Gửi tin riêng, tạo nhóm và kiểm tra tin nhóm ở người nhận.
- Dừng ứng dụng, đổi DB sang DB demo thứ hai đã import, thay host thành 127.0.0.1 và đổi cổng trong cả hai file. Chạy lại cùng JAR và kiểm tra kết nối. Không cần build lại.
- ConfigLoader đọc config.properties ở thư mục hiện hành hoặc release/config.properties. Chỉ định file riêng bằng `java -Dapp.config=client.properties -jar user.jar` hoặc CHATAPP_CONFIG. Các biến môi trường ghi đè giá trị tương ứng, ví dụ CHATAPP_SERVER_PORT. Nếu đường dẫn đã chỉ định sai, ứng dụng báo lỗi.
- Lưu VERSION.txt, SHA-256 của ZIP, OS, Java, log đã che thông tin riêng và kết quả thử. Tắt server bằng Ctrl+C.

## Build từ mã nguồn

Tại gốc Git checkout sạch với Git và JDK 21, chạy `./mvnw -B -ntp clean verify -Prelease` (Windows dùng `.\mvnw.cmd`). Lấy target/chat-*.zip hoặc target/release/. Build riêng cho từng nền tảng. JAR thư viện trực tiếp trong target/ không phải launcher. Xem docs/testing/rel-01.md trong repo để chạy kiểm tra TCP tự động.
