# QA-00 — Test Plan sprint 28/11–11/12/2026

Owner và QA coordinator là Nguyễn Trịnh Tuấn Văn (@TuanVan-Hcmus). Phú
(@pzerosix0509) review Test Plan và tooling. Hiếu (@wrenevens) góp ca User.
Baseline M1 đến 23:59 ngày 29/11/2026, giờ Việt Nam. Cập nhật case xuyên sprint #7.
Ước lượng ban đầu của QA-00 là 6 giờ. Unit test tính trong từng feature.

## Phạm vi và tài liệu dùng chung

- [Ma trận yêu cầu](qa-00-requirements.csv) bao phủ A1–A9, U1–U12, các mục con,
  hạ tầng và bộ nộp theo [đề](../requirements.txt). Các mã `INF` bao phủ nền tảng
  sprint và các mã `PKG` bao phủ yêu cầu nộp bài. Mỗi dòng nối tới case và issue.
- [Danh mục case](qa-00-cases.csv) liệt kê priority, cấp test, suite, dữ liệu,
  preconditions, steps, expected và trường ghi kết quả. ID `TC-QA...` ổn định,
  trạng thái baseline là `Not run`. Mỗi lần kiểm thử tạo một execution riêng.
- [Suite và dữ liệu](qa-00-suites-and-data.md) quy định smoke sau mỗi build,
  full regression trước RC, oracle và các ca quyền.
- [Mẫu execution và bug](qa-00-templates.md) dùng chung cho feature và release.
- [Bàn giao QA và tiêu chí đóng](qa-00-handoff.md) chỉ rõ case, cổng vào/ra
  của #32/#33/#34/#37/#39, trạng thái xác nhận và điều kiện đóng QA-00.
- [Kết quả kiểm chứng baseline](qa-00-evidence.md) ghi commit, môi trường,
  kết quả local/CI và các ca nghiệp vụ đang chờ điều kiện chạy.
- [CORE-01](core-01-test-cases.md), [DATA-01](data-01-test-cases.md) và
  [USER-01](user-01-test-cases.md) giữ case ID chi tiết và lệnh riêng.
  QA-CORE01 nối với TC-CORE01-001…012. QA-DATA dùng TC-DATA-001…020 và NEG.
  QA-USER-001 dùng TC-USER-AUTH/SESSION/PACKET/FXML và ca tích hợp trong #12.

## Trách nhiệm và lịch

| Developer | Tester độc lập | Phần việc |
|---|---|---|
| Phú | Văn | Protocol/server, chat backend, bảo mật, build/release và các issue giao Phú |
| Hiếu | Phú | User, social, Group UI và các issue giao Hiếu |
| Văn | Hiếu | DB/auth/Admin và các issue giao Văn |

Developer viết unit test và cung cấp evidence trước bàn giao. Tester chéo chạy
case và ký kết quả theo build, reviewer xác nhận thay đổi. Điều phối viên giữ
ma trận, theo dõi blocker và nhắc review case trước QA. Từng người xác nhận
phân công thật tại #41. Các vai trò trong bảng là phân công của issue.

1. M1 lập baseline, review mức ưu tiên, ca âm, dữ liệu và các case còn chờ.
2. Khi chốt case mỗi feature, owner tái ước lượng dev + unit/IT, tester ước lượng
   test chéo + retest. Ghi dự kiến/đã dùng/việc còn lại trong issue và #7 nếu rủi ro
   vượt milestone. Phú điều phối người hỗ trợ. Giữ đủ yêu cầu bắt buộc và test âm.
3. Mỗi build đủ tiền điều kiện chạy smoke. Trước RC và bộ nộp chạy full regression.
   Báo blocker ngay ở feature/QA và tại #7 nếu ảnh hưởng deadline 11/12/2026.

## Môi trường, test level và evidence

- JDK 21, Maven Wrapper, JUnit, PostgreSQL 17, psql, Python 3 cho runner SQL.
  Ghi patch version JDK/DB, OS, commit/PR hoặc SHA-256 JAR, mô tả cấu hình,
  seed/fixture và log. Luồng Linux cần Xvfb cho JavaFX startup.
- Unit `*Test` qua Surefire, độc lập socket/DB/email/LLM thật. Dùng test double tại
  ranh giới, inject Clock/fake scheduler và kiểm tra state/boundary thay sleep.
- Integration `*IT` qua Failsafe khi profile có điều kiện phù hợp. PostgreSQL
  biệt lập hoặc service CI. Tạo/dọn fixture tự động; runner DATA-01 có thể giữ
  DB test đến hết lượt Failsafe để kiểm tra seed. DB demo/chung dành cho demo.
- UI/acceptance dùng bản build và socket/DB thật. Ca SMTP/LLM dùng provider test
  thật theo [dữ liệu](qa-00-suites-and-data.md); fake phục vụ kiểm tra có kiểm soát.
- Lệnh chuẩn trên Windows là `.\mvnw.cmd -B -ntp verify`, trên Linux/macOS là
  `./mvnw -B -ntp verify`. Bật PostgreSQL theo hướng dẫn DATA-01. Không dùng
  lệnh unit-only để ghi Pass cho toàn suite. Trên Linux chạy thêm
  `xvfb-run -a ./mvnw -B -ntp -Pui-smoke verify` cho kiểm tra khởi tạo JavaFX.
- Trong CI, kiểm cả Surefire, Failsafe và JaCoCo report, số test thực thi > 0,
  zero skipped cho các suite bắt buộc. Dùng probe CORE-01 kiểm tra unit/IT fail,
  skip, hụt coverage đều chặn verify, rồi xác nhận clean verify khôi phục xanh.
  JaCoCo kiểm ≥80% line và ≥70% branch theo include cho class logic mới/thay đổi.
  Đối chiếu include trong `pom.xml` mỗi PR, cập nhật khi thêm logic và loại rõ DTO,
  code sinh tự động, JavaFX view. Với đề xuất ngoại lệ, review rủi ro/case bù
  và ghi quyết định trước merge. [Gate thực thi](core-01-test-cases.md)
- Kiểm tra ma trận khi sửa danh mục bằng `python .github/scripts/verify_qa_plan.py`.
  CI Linux chạy cùng validator. Validator kiểm độ phủ và liên kết hai chiều,
  quy tắc tester chéo, suite smoke và evidence tối thiểu cho trạng thái đã ghi.

## Quy trình áp dụng cho từng feature

1. Developer và tester review case trước khi code vào luồng nghiệm thu. Bao gồm
   happy path, negative, boundary, bảng quyền và side effect cần quan sát.
2. Developer chạy unit/IT, ghi build/evidence. Xác nhận CI thật trên commit PR
   và các dependency đủ để tích hợp. Đổi sang `qa:ready` khi tester có thể tái tạo.
3. Tester nhận build, đổi `qa:in-test`, chạy case và ghi expected/actual theo
   [mẫu execution](qa-00-templates.md). Dùng đúng một label `qa:*` hiện hành.
4. Khi Fail, tester tạo bug và triage trong ngày cùng Phú và owner. Developer
   ghi root cause, fix PR, ca regression và commit retest, rồi gắn `qa:retest`.
5. Tester lặp đúng bước tái hiện, chạy regression vùng ảnh hưởng. Nếu còn lỗi,
   giữ hoặc mở lại bug với evidence. Nếu đạt, tester xác nhận và đóng bug.
6. Reviewer/tester xác nhận acceptance trên đúng build tích hợp rồi mới ghi
   `qa:passed` và đóng feature. Trạng thái `Blocked` và `Not run` chưa đạt.
   Developer không ký QA cho phần mình. Merge PR chưa xác nhận kết quả QA.

## Điều kiện phát hành

Mọi yêu cầu bắt buộc phải Pass trên đúng commit/JAR sẽ nộp. S1/S2 còn mở chặn
phát hành. S3/S4 chỉ được giữ khi Phú và tester chấp nhận bằng văn bản, nêu tác
động, cách tránh và ghi hạn chế trong tự đánh giá. Các ngoại lệ vẫn phải đáp
ứng đầy đủ đề. Đối chiếu thành phẩm trên ba máy ở QA-04 và REL-02.

Liên kết [QA-00 #41](https://github.com/pzerosix0509/java-chat-system/issues/41),
[CORE-01 #8](https://github.com/pzerosix0509/java-chat-system/issues/8) và
[Sprint #7](https://github.com/pzerosix0509/java-chat-system/issues/7).
