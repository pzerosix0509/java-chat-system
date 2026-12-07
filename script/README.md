# Cài database và dữ liệu demo DATA-01

PostgreSQL 17, UTF-8, công cụ `psql`. Chủ sở hữu bảng cần quyền tạo extension
`pgcrypto`. Schema gốc được sửa tại `database/sql/schema/`. File `02` và `05`
là bản đóng gói cho bài nộp. Sau khi sửa nguồn, đồng bộ thủ công và chạy bộ test
để kiểm tra hai bản còn khớp. Thư mục `script/` có thể được copy riêng để nộp.

## Tạo DB mới

Xem [hướng dẫn PostgreSQL local](../docs/database-setup.md) để cài PostgreSQL,
import schema từ `database/sql/`, cấu hình server và chạy integration test.

Các lệnh dưới đây chạy từ thư mục gốc repo. Role `chat_app` cần được tạo trước
bằng tài khoản quản trị, đặt mật khẩu tương tác bằng `\password chat_app`.
Mật khẩu kết nối được cung cấp bằng prompt hoặc `.pgpass` riêng của máy.

```powershell
psql -h localhost -U postgres -d postgres -c "CREATE ROLE chat_app LOGIN;"
psql -h localhost -U postgres -d postgres
# Trong psql, chạy \password chat_app rồi \q.
psql -h localhost -U postgres -d postgres -f script/01_create_database.sql
psql -h localhost -U chat_app -d chat_app_db -f script/install.sql
psql -h localhost -U chat_app -d chat_app_db -f script/06_utility_queries.sql
```

`01` tạo `chat_app_db`, chạy một lần. Có thể đổi tên và owner bằng
`-v db_name=ten_db -v db_owner=ten_role`. Lệnh CREATE DATABASE chạy ngoài transaction.
`install.sql` dùng `\ir`, chạy lần lượt `02`, `03`, `05`, `04` từ vị trí file.
Đường dẫn include vẫn đúng khi terminal ở thư mục khác. `02` tạo bảng, ràng buộc,
index và trigger trong một transaction. `03` ghi nhận các ràng buộc đã tạo.
`05` tạo view. `04` nạp seed trong một transaction riêng.
`ON_ERROR_STOP` khiến lỗi làm psql thoát với mã khác 0. Khi install bị ngắt,
sửa nguyên nhân rồi chạy lại install trên DB demo đó.

## Dữ liệu demo

Chỉ dùng seed trong DB phát triển/demo biệt lập. Các tài khoản `demo_admin`,
`demo_an`, `demo_binh`, `demo_chi`, `demo_locked` cùng mật khẩu `DemoChat@2026`.
Mật khẩu được lưu bằng Argon2id, đã có test kiểm chứng bằng Password4j.
`demo_admin` có ADMIN. Bốn tài khoản còn lại có USER; `demo_locked` đang LOCKED.

Bộ seed có 5 user, 2 tình bạn, 1 lời mời chờ, 1 block, 1 chat riêng, 2 nhóm,
8 dòng thành viên, 6 tin nhắn, 1 spam report, 1 tin bị ẩn, 1 mốc xóa lịch sử,
23 session đã kết thúc ở 2025–11/2026, 23 log đăng nhập, 2 reset token và 1 log LLM.
Metadata log LLM chỉ minh họa dữ liệu báo cáo. Integration test đăng nhập thật
và gọi LLM thật được nghiệm thu trong các issue tính năng tương ứng.

Nhóm `[DATA-01] Encrypted demo` có khóa phiên bản 1 và 2. Chi rời nhóm trước
tin phiên bản 2 và chỉ có envelope phiên bản 1. Có 5 envelope thực sự mở được,
2 ciphertext AES-256-GCM và public key RSA-3072 thật. Private key demo được công
khai riêng trong `src/test/resources/data01/crypto-fixture.properties` để tester
kiểm chứng. Các khóa này dành riêng cho test; tài khoản thật cần client tạo khóa mới.
Server DB chỉ chứa public key, envelope và ciphertext.

Chạy lại `04_sample_data.sql` giữ nguyên các bản ghi seed trên DB demo chưa bị
thay đổi bởi các luồng nghiệp vụ. Các lần seed đồng thời được tuần tự hóa bằng
transaction advisory lock. Sequence identity có thể tăng dù số dòng giữ nguyên.
Seed dùng mốc thời gian cố định để kết quả kiểm thử ổn định.

Để kiểm tra tìm kiếm user và phân trang với dữ liệu lớn hơn, chạy thêm seed tùy
chọn `07_search_test_users.sql`. Script tạo `test_user_001` đến
`test_user_100`, tất cả có mật khẩu `DemoChat@2026` và role `USER`; có thể chạy
lại an toàn trên DB demo:

```bash
psql -h localhost -U chat_app -d chat_app_db -f script/07_search_test_users.sql
```

## Nâng cấp DB cũ

Sao lưu DB và dừng server ứng dụng trước khi nâng cấp. Xác định schema nguồn.
DB PostgreSQL trước các cột ngữ cảnh LLM chạy `001`, rồi `002`. DB đã có các cột
LLM và còn thiếu public key/ràng buộc mới chạy `002`.

```powershell
psql -h localhost -U chat_app -d chat_app_db -f script/migrations/001_add_llm_usage_context.sql
psql -h localhost -U chat_app -d chat_app_db -f script/migrations/002_update_auth_and_conversation_constraints.sql
  psql -h localhost -U chat_app -d chat_app_db -f script/migrations/003_single_session.sql
```

DB mới từ schema hiện tại đã có các thay đổi này. CREATE TABLE IF NOT EXISTS
giữ nguyên bảng đang tồn tại, do đó chạy lại `02` không thay thế quy trình migration.
DB đã có schema trước AUTH-02 cần chạy `script/migrations/004_password_reset_request_id.sql` trước khi bật luồng Quên mật khẩu. Migration giữ nguyên các dòng cũ và bổ sung định danh công khai cho các OTP phát hành sau nâng cấp. Cài DB trống qua `script/install.sql` đã bao gồm cột này.

Migration `002` kiểm tra sai loại hội thoại, phiên bản khóa và dữ liệu tin nhắn.
Nếu gặp vi phạm, transaction rollback và thông báo để chủ dữ liệu xử lý.
Mỗi migration có thể chạy lại; bộ test kiểm tra dữ liệu được bảo toàn.

## Kiểm chứng độc lập

Xem `docs/testing/data-01-test-cases.md`. Script kiểm thử cần Python 3, `psql`
và PostgreSQL 17. Role kiểm thử cần CREATEDB. Script tự tạo tên DB riêng.

```powershell
$env:PGHOST='127.0.0.1'
$env:PGPORT='5432'
$env:PGUSER='tai_khoan_kiem_thu'
$env:PGPASSWORD='<mat-khau-kiem-thu>'
python .github/scripts/verify_database.py --keep-databases
```

Log và SHA-256 các file SQL nằm trong `target/data01-evidence/`.
Trong PostgreSQL thật, cần dùng thêm ca âm để chứng minh constraint từ chối dữ liệu.
Tester ghi trạng thái độc lập theo QA-00. Báo cáo developer dùng để bàn giao review.

## CHAT-01

DB đã có migrations 001–004 chạy thêm `migrations/005_direct_message_idempotency.sql`.
DB đã có migrations 001–005 chạy thêm `migrations/006_admin_status.sql` trước khi chạy server mới. Migration giữ nguyên dữ liệu và trạng thái tài khoản hiện có.
Schema mới đã bao gồm cột và unique index này. Hướng dẫn: [CHAT-01](../docs/chat-01.md).
