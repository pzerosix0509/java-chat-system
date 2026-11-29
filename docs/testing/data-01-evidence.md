# DATA-01 developer evidence

Ngày kiểm thử 29/11/2026, múi giờ Asia/Saigon. Base commit 22d21a4742008d3b56eff3281dc3036ef1236410.
Nhánh main giữ nguyên. Thay đổi đang ở working tree; agent chưa commit hoặc push.
Kết quả local là Pass cho 60 ca PostgreSQL, 113 unit test và 7 integration test,
zero failures/errors/skips. Maven clean verify thành công sau các negative probes.
DbUtil đạt 93.33% line coverage, quality gate toàn bộ 5 class đạt ngưỡng repo.

## Môi trường

Windows x64, OpenJDK 21.0.2, Maven Wrapper 3.9.16, PostgreSQL/psql 17.6 native
chạy biệt lập ở loopback port 55439. Tool/cache/data nằm trong work của chat,
không cài service PostgreSQL toàn hệ thống. PostgreSQL đã được dừng sau kiểm thử.
Các DB test được giữ trong cluster test riêng để truy vết. Tài khoản/khóa seed
là dữ liệu demo công khai.

## Đầu ra và kiểm chứng

- Rà soát 19 bảng, 33 FK, 28 CHECK, 58 index, 3 trigger và view bạn bè.
- Schema gốc tại database/sql/schema, bản nộp script/ khớp bằng kiểm tra tự động.
- script/install.sql chạy từ thư mục khác trên bản copy chỉ có script/.
- Seed dùng hash Argon2id xác minh được, 5 user/role, social, direct/group,
  report, reset token, LLM metadata, 23 phiên và lịch sử trong 2 năm.
- Nhóm mã hóa có public key RSA thật, 5 envelope và ciphertext AES-GCM cho
  2 phiên bản. Test mở đúng khóa, từ chối sai private key và ciphertext bị sửa.
- Seed lần hai và hai phiên chạy đồng thời giữ nguyên mọi dòng trong 19 bảng.
- Ca dữ liệu sai bị PostgreSQL từ chối với SQLSTATE kỳ vọng.
- Migration 001+002 chạy trên legacy DDL commit 22d21a4 có dữ liệu trước nâng cấp,
  catalog khớp schema mới và dữ liệu cũ giữ nguyên. Chạy lại migration thành công.
- Dữ liệu legacy sai loại làm 002 rollback, giữ nguyên catalog và dữ liệu.
- DbUtil cấp connection HikariCP, UTC, try-with-resources và transaction rollback.
- ConfigCheck --connect-db chạy qua factory mới từ cấu hình ngoài thành công.
- CI được bổ sung SQL runner, JUnit seed/JDBC và upload evidence.

## Lệnh đã chạy

SQL acceptance runner được gọi bằng psql 17.6 cùng PGHOST/PGPORT/PGUSER/PGPASSWORD
trong môi trường test riêng. Chi tiết các lệnh SQL nằm trong psql.log.

```text
python .github/scripts/verify_database.py --psql <psql17> --keep-databases
mvnw.cmd -B -ntp verify
python .github/scripts/verify_quality_gates.py <evidence-directory>
mvnw.cmd -B -ntp -Pconfig-check -Dapp.config=<test-config> -Dexec.args=--connect-db compile exec:java
git diff --check
```

Các lệnh Maven dùng JAVA_HOME JDK 21 và cache trong work của chat để phù hợp
quyền ghi. Negative probes cố ý làm build thất bại ở unit, skipped, integration
và coverage. Cuối quy trình, source probe được gỡ và clean verify xanh trở lại.

## Điều kiện hoàn thành issue còn chờ

| Điều kiện | Trạng thái |
|---|---|
| Triển khai DATA-01 và developer tests local | Pass |
| CORE-02/AUTH-01/SEC-01 review contract và tích hợp | Pending |
| Dependency CORE-01 nghiệm thu chính thức | Pending xác nhận, issue GitHub vẫn open khi kiểm tra |
| GitHub Actions chạy trên commit PR | Not run, chưa push |
| Tester Duy Hiếu review testcase, retest, regression | Not run |
| Reviewer xác nhận schema/quyền | Pending |
| PR tích hợp và checklist đủ để đóng issue | Pending |

Vì issue yêu cầu review/tester độc lập và code tích hợp, DATA-01 chưa đủ điều
kiện đóng. Báo cáo này ghi nhận bằng chứng developer. Chọn RSA/AES và định dạng
fixture là đề xuất DATA-01, cần SEC-01 xác nhận cho luồng ứng dụng thật.
Mỗi tài khoản một public key và username/email phân biệt hoa thường là quyết
định của Văn trong chat. Luồng session credential, key recovery, quyền lịch sử,
nonce nhiều người gửi và DTO cuối cùng được liệt kê trong data-01-contract.md.

## Nguồn evidence

target/data01-evidence chứa summary.json, psql.log và SHA-256 SQL được kiểm thử.
target/surefire-reports, target/failsafe-reports và target/site/jacoco chứa
báo cáo Java. File zip bàn giao chứa bản sao của các báo cáo, negative-gate
logs, ConfigCheck log và manifest mã nguồn cho working tree đã kiểm thử.
Sau khi commit, tester dùng commit đó và đối chiếu manifest trước khi retest.
