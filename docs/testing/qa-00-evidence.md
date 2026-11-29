# QA-00 — Kết quả kiểm chứng baseline

Lượt chuẩn bị và kiểm tra hoàn tất ngày 30/11/2026, giờ Việt Nam. Mốc 23:59
ngày 29/11 trong #41 đã qua. Baseline ứng dụng là
`097f93c9a145f53de6b0911a3828f36f21d373ce` trên `main`. Tài liệu và validator
QA-00 đang ở working tree. Các kết quả dưới đây là kiểm chứng do người triển
khai chuẩn bị. Việc review ba người và kiểm thử chéo được ghi nhận riêng.

## Kết quả kiểm tra thực tế

| Phạm vi | Môi trường và kết quả | Evidence |
|---|---|---|
| Danh mục và ma trận QA-00 | Validator chạy local, đạt 74 mục yêu cầu, đủ 32 issue #8–#39, 64 case và 5 ca smoke | `python .github/scripts/verify_qa_plan.py` |
| Test âm của validator | Fixture tạm mô phỏng thiếu U12g, liên kết case sai, tự kiểm phần mình, Pass thiếu evidence và thiếu ca smoke. Cả năm nhận mã thoát 1 với lý do phù hợp | Bản tóm tắt probe trong gói evidence bàn giao |
| Import, seed, migration và ràng buộc | Windows x64, PostgreSQL/psql 17.6, cluster test riêng, `verify_database.py --keep-databases --output …`; 60 ca đạt | `summary.json`, `psql-acceptance.log` |
| Unit, PostgreSQL IT và coverage | Windows x64, OpenJDK 21.0.2, Maven Wrapper 3.9.16, PostgreSQL 17.6. `clean verify` cuối đạt 113 unit và 7 IT, 0 failure/error/skip; JaCoCo gate đạt | JUnit totals, coverage CSV và log kết thúc build |
| Negative gate và khôi phục | `verify_quality_gates.py` dùng build cùng baseline. Unit fail, IT fail, skipped test và coverage hụt đều khiến verify fail; gỡ probe rồi clean verify xanh | Năm log kiểm chứng gate; source probe đã được dọn |
| GitHub Actions hiện hữu | Run 46284884927 của commit `097f93c` xanh trên Linux, Windows và macOS; JavaFX startup trên Linux xanh; job PostgreSQL 17 và bước prove negative gates thành công | [CI baseline và artifacts](https://github.com/pzerosix0509/java-chat-system/actions/runs/46284884927) |

CI tại commit trên chạy workflow trước khi có thay đổi QA-00. Bước validator
Linux đã được thêm local, cần GitHub Actions chạy lại trên commit chứa QA-00.
JUnit PostgreSQL local dùng `core01_test` và DB seed sinh riêng cho DATA-01.
PostgreSQL đã dừng sau test. Gói bàn giao chỉ gồm evidence local dùng dữ liệu test.

## Một bản ghi execution để đối chiếu

| Trường | Giá trị |
|---|---|
| Case | TC-QADATA-001, INF-02/PKG-02, DATA-01 #9, P0 |
| Tiền điều kiện | PostgreSQL 17.6 trên loopback và thư mục tạm chứa riêng script/ |
| Dữ liệu | Bản seed DATA-01, dữ liệu mã hóa chỉ dành cho fixture test |
| Bước | Import standalone từ cwd khác; chạy lại seed tuần tự và đồng thời |
| Expected | 19 bảng; kết quả các lần seed giữ nguyên tất cả dòng |
| Actual | Import đạt; runner đối chiếu fingerprint trước/sau đạt trên cả hai lần chạy |
| Lượt chạy | Kiểm chứng developer, Pass, 30/11/2026 +07:00, ứng dụng `097f93c` |
| Evidence | TC-DATA-002/003/005/006 trong summary.json của runner SQL |
| QA độc lập | Not run trong baseline QA-00; tester chéo được phân công là Hiếu |

## Điều kiện đang chờ

- Ba thành viên xác nhận phân công và review case trên cùng baseline. #41 chưa
  có bình luận xác nhận tại thời điểm kiểm tra. CORE-01 #8 vẫn open, dù pipeline
  đã có kết quả xanh. Bằng chứng ba máy của JDK/lệnh build do nhóm xác nhận.
- **Smoke nghiệp vụ Blocked** trên baseline: ServerMain hiện dừng ở bootstrap,
  chưa có listener/route thật của CORE-02 #10. Các ca User/Admin/Chat/Group
  cần các tính năng liên quan được tích hợp. JavaFX startup hiện có kiểm tra
  entrypoint và FXML.
- **Full regression và kiểm tra gói nộp Not run**: chưa có RC/JAR trong
  thư mục release của baseline, cần REL-01 #35 và QA-04 #37. SMTP/LLM end-to-end
  cần build tích hợp và provider test thật.
- QA-01/02/03/04 và REL-02 đã có hướng dẫn áp dụng trong
  [bàn giao](qa-00-handoff.md). Các owner cần xác nhận sử dụng mẫu và ghi kết quả
  ở issue của mình. Phú và Hiếu cần xác nhận phần review được giao.

Chưa đủ điều kiện đóng [QA-00 #41](https://github.com/pzerosix0509/java-chat-system/issues/41)
hay ghi QA passed cho baseline. Xem blocker và owner trong tài liệu bàn giao.
