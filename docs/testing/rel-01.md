# REL-01 · TC-QAREL-001

[Issue #35](https://github.com/pzerosix0509/java-chat-system/issues/35) · [Hướng dẫn build và chạy](../../release/README.md)

## Kiểm tra lặp lại

Dùng PostgreSQL 17 biệt lập có seed từ script/install.sql. Giải nén ZIP vào thư mục mới ngoài repo. Ghi lại VERSION.txt và SHA-256 của ZIP. Cấu hình server.local.properties và config.properties theo hướng dẫn. Khởi động server.jar trước. Từ thư mục vừa giải nén, đặt REL_TEST_PORT bằng cổng đã chọn trong config.properties, sau đó chạy bằng JDK 21.

```powershell
$env:REL_TEST_PORT = '19531'
java -cp user.jar 'D:\path\to\repo\build-tools\SmokeRelease.java'
```

Chương trình kiểm tra chỉ dùng thư viện đã phát hành. Nó đăng nhập demo_admin qua AdminAuthService, đăng xuất, đăng nhập demo_an và demo_binh qua TCP, gửi tin riêng, tạo nhóm và gửi tin nhóm. Mỗi tin phải có ACK khớp sự kiện nhận và bản ghi lịch sử. Thử nghiệm ghi dữ liệu, chỉ dùng DB demo dùng một lần. Kiểm tra màn hình riêng bằng java -jar admin.jar --smoke và java -jar user.jar --smoke.

## Tự kiểm tra Windows

Thử trên Windows 11 x64 với Temurin 21.0.12 cho server và Zulu FX 21.0.13.1 cho UI. Windows App Control chặn glass.dll khi dùng Temurin cho UI. Giữ nguyên policy và dùng Zulu FX có chữ ký. Hai DB riêng rel01_a và rel01_b trên PostgreSQL 17.6 cổng 56435 được nạp qua JDBC theo thứ tự script/install.sql. Hai lần chạy cùng ZIP với localhost cổng 19531 và 127.0.0.1 cổng 19532 đều mở màn hình đăng nhập, xác thực hai vai trò, chuyển tin riêng và nhóm đúng lịch sử.

Xem PR để đối chiếu hash và log thực tế. CI kiểm tra ZIP trên Linux với Xvfb và một DB riêng. Mỗi nền tảng có artifact riêng. Mở màn hình và kiểm tra giao thức là hai bước riêng, cần Văn kiểm tra chéo thao tác trực tiếp trên UI theo #41 trước khi nghiệm thu.
