# QA-01 · Kiểm thử server và PostgreSQL

[Issue #32](https://github.com/pzerosix0509/java-chat-system/issues/32) · TC-QAQASRV-001 · Phú tự kiểm tra, Văn xác nhận độc lập.

## Chạy lại trên DB riêng

Dùng JDK 21, PostgreSQL 17 dùng một lần, psql và Python 3. Tạo DB trống core01_test trong cụm riêng. Tài khoản test cần quyền tạo DB và sử dụng pgcrypto. Đặt PGHOST, PGPORT, PGUSER, PGPASSWORD cho cụm này trong phiên PowerShell. Không dùng DB demo hoặc DB chung.

```powershell
python .github/scripts/verify_database.py --keep-databases
if ($LASTEXITCODE) { throw "DATA-01 failed" }
$db = (Get-Content -Raw target/data01-evidence/summary.json | ConvertFrom-Json).fresh_database
$base = "jdbc:postgresql://${env:PGHOST}:${env:PGPORT}"
$env:CHATAPP_DATA01_DB_URL = "$base/$db"
$env:CHATAPP_TEST_DB_URL = "$base/core01_test"
$env:CHATAPP_TEST_DB_USERNAME = $env:PGUSER
$env:CHATAPP_TEST_DB_PASSWORD = $env:PGPASSWORD
.\mvnw.cmd -B -ntp clean verify
```

Sau khi thu báo cáo, hủy cụm test dùng một lần. GroupChatIT tạo schema ngẫu nhiên từ database/sql/schema (00 đến 40) và xóa sau từng test. Trên GitHub Actions, job PostgreSQL lưu JUnit và JaCoCo trong artifact postgres-quality-gates. Xem log QA-01 trong TEST-com.chatapp.server.GroupChatIT.xml để đối chiếu ID. Nếu thiếu báo cáo GroupChatIT, PingIT hoặc SecurityAuditIT thì bước verify thất bại.

## Phạm vi và kết quả tự kiểm tra

- GroupChatIT chạy 3 client TCP, mỗi client gửi 20 tin riêng theo vòng và 20 tin vào cùng nhóm. Đối chiếu từng ACK với hàng SQL, kiểm tra 180 lượt nhận trước retry, lịch sử nhóm tăng theo ID trên cả 3 máy khách và 3 lần gửi lại cùng khóa. Retry kiểm tra ACK và dữ liệu lưu, không yêu cầu transport chỉ phát event một lần.
- GroupChatIT kiểm tra 8 logout, 7 lần đăng nhập lại và khôi phục token, 8 socket ngắt giữa gói. Từng luồng xử lý phải kết thúc trong 5 giây. Phép đo chỉ bao gồm virtual thread xử lý kết nối của server.
- DirectMessageIT kiểm tra commit, retry, khởi động lại, đồng bộ offline, phân trang, ẩn và xóa lịch sử. GroupChatIT và GroupCryptoIT kiểm tra quyền thành viên và chat nhóm.
- ProtocolTest và PingIT kiểm tra gói phân mảnh, sai định dạng, loại lạ và timeout. AccountAuthIT kiểm tra heartbeat hết hạn và resume. SecurityAuditIT kiểm tra tài khoản bị khóa khi đang kết nối.

Bản chạy local đầu tiên trên Windows, JDK 21.0.12, Maven 3.9.16 và PostgreSQL 17.6, từ nền 9a40427 với hai test mới trước khi siết điều kiện báo cáo. Dữ liệu mẫu DATA-01 nạp qua JDBC từ script 02–04 vào DB riêng. Kết quả 277 unit và 82 integration test, 0 lỗi, 0 bỏ qua. JaCoCo đạt ngưỡng cấu hình. DB từ 0 lên 120 hàng, ID 1–120, cả 23 luồng kết thúc và 0 phiên mở sau logout cuối.

Kết quả CI theo commit nằm ở tab Checks của PR. Cần tester xác nhận độc lập theo #41 trước khi đóng #32.
