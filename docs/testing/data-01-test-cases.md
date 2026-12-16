# DATA-01 test plan và bàn giao QA

Yêu cầu #9 và QA-00 #41. Owner code là Văn. Tester độc lập là Duy Hiếu.
Tất cả các ca bên dưới cần tester xác nhận riêng trên commit PR.
Developer ghi kết quả chạy thực tế trong data-01-evidence.md và báo cáo máy.

## Môi trường và cách chạy

JDK 21, Maven Wrapper 3.9.16, Python 3, psql và PostgreSQL 17.
PGHOST/PGPORT/PGUSER/PGPASSWORD trỏ đến server kiểm thử riêng, role có CREATEDB.
Script .github/scripts/verify_database.py tạo tên DB data01_<random>_*,
copy riêng script/ vào đường dẫn có khoảng trắng, chạy từ cwd khác repo.
Mặc định script dọn các DB do nó tạo. --keep-databases giữ lại cho SeedDataIT.

```powershell
python .github/scripts/verify_database.py --keep-databases
$result = Get-Content target/data01-evidence/summary.json -Raw | ConvertFrom-Json
$env:CHATAPP_DATA01_DB_URL = "jdbc:postgresql://$($env:PGHOST):$($env:PGPORT)/$($result.fresh_database)"
$env:CHATAPP_TEST_DB_URL = "jdbc:postgresql://$($env:PGHOST):$($env:PGPORT)/core01_test"
$env:CHATAPP_TEST_DB_USERNAME = $env:PGUSER
$env:CHATAPP_TEST_DB_PASSWORD = $env:PGPASSWORD
.\mvnw.cmd -B -ntp verify
```

Tạo trước core01_test bằng role kiểm thử. Đây là DB riêng cho test config/JDBC.
Nếu chạy clean verify, đặt --output của SQL runner ngoài target để giữ log.
CI chạy SQL runner vào RUNNER_TEMP, rồi clean verify và upload cả hai bộ report.
Biến CHATAPP_DATA01_DB_URL chỉ cần khi bật postgres-it. Thiếu điều kiện test
được ghi nhận là lỗi/blocker; suite đã bật phải thực sự chạy.

## Ma trận ca kiểm thử

| Nhóm ca | Mục tiêu và expected | Evidence |
|---|---|---|
| TC-DATA-001 | Bản nộp khớp schema và migration gốc | summary.json, SHA-256 |
| 002–004 | DB trống, script độc lập, đủ 22 bảng ứng dụng và chạy report | psql.log |
| 005–006 | Seed lần hai và hai phiên đồng thời giữ nguyên mọi dòng | Fingerprint 22 bảng |
| 007–008 | An có bạn trực tiếp/cấp hai 1/1, 23 phiên trong 2 năm | SQL assert |
| NEG | Duplicate/FK/CHECK, trạng thái, thời gian, subtype, khóa và tin mã hóa bị từ chối với SQLSTATE | psql.log |
| 009 | Username/email khác hoa thường được chấp nhận, rollback dữ liệu thử | SQL assert |
| 010, 020 | Trigger updated_at ở users/conversations/chat_groups | SQL assert, rollback |
| 011–013 | DB legacy có dữ liệu, 001+002 nâng cấp đúng catalog, giữ mọi dòng và chạy lại được | Fixture commit 22d21a4, catalog/fingerprint |
| 014 | Legacy sai loại hội thoại làm migration rollback toàn bộ | Catalog và dữ liệu trước/sau |
| 015–016 | Include nguồn chạy từ cwd khác, catalog khớp bản nộp | psql.log |
| 017–018 | Chạy lại DDL giữ dữ liệu, nâng cấp DB thêm dở cột | SQL assert |
| 019 | Đủ FK/CHECK/index/trigger hợp lệ theo schema | Catalog audit |
| DbUtilTest | Commit, lỗi SQL/runtime/error, rollback lỗi, commit lỗi, close | Surefire XML |
| DbUtilIT | JDBC thật, UTC, PreparedStatement, commit, rollback ghi dở và pool reset | Failsafe XML |
| SeedDataIT | Mật khẩu đúng/sai, role/status, public key, 5 envelope/2 phiên bản, sai private key và ciphertext bị sửa | Failsafe XML |

Mốc activity fixture cố định từ 2025-01 đến 2026-11. Tất cả session seed đã kết
thúc. Dữ liệu LLM thể hiện metadata demo. AUTH/socket, SMTP/LLM live và quyền
GROUP/KEY được QA trong issue sở hữu chức năng khi các dependency tích hợp.

## Quy trình QA

Review testcase trước khi qa:ready. Dev tự kiểm tra, lưu environment/commit hoặc
base commit + working-tree hash, SQL logs, JUnit XML và coverage. Tester ghi
Pass/Fail/Blocked/Not run theo ca. Bug cần steps, expected/actual, build, TC-ID
và severity/priority. Sau fix, retest và regression phạm vi ảnh hưởng.
Owner/tester xác nhận rồi mới qa:passed và đóng issue sau tích hợp.
