# QA-00 — Mẫu execution, defect và xác nhận

## Test execution

Sao chép mẫu cho mỗi TC-ID hoặc dùng một bản export danh mục case theo build.
Giữ kết quả cũ khi retest để truy vết lần thất bại. Các trường actual, tester,
date, build và evidence được điền từ lần chạy thật.

```text
TC-ID =
Requirement / feature issue =
Priority / test level / suite =
Preconditions =
Data ID và seed/fixture version =
Steps =
Expected =
Actual =
Status = Pass | Fail | Blocked | Not run
Tester =
Ngày giờ / timezone =
Commit HEAD hoặc JAR/ZIP SHA-256 =
OS / JDK / PostgreSQL / config alias =
Evidence link (log, JUnit/coverage, ảnh, truy vấn) =
Bug ID / blocker ID =
Retest of build / regression case IDs =
```

- **Pass** khi actual khớp expected và evidence thuộc đúng build.
- **Fail** khi chạy được nhưng actual lệch kỳ vọng, ghi bug nếu tái hiện được.
- **Blocked** khi thiếu điều kiện tích hợp hoặc môi trường, ghi dependency và
  cách gỡ chặn.
- **Not run** khi chưa bắt đầu. Không điền actual hay người xác nhận giả.

## Bug report

```text
Tiêu đề [BUG][module] Mô tả ngắn
Labels = bug, severity:s1|s2|s3|s4, priority:p0|p1, area
Milestone =
Feature issue / TC-ID =
Build commit hoặc JAR SHA-256 =
Environment =
Preconditions / test data =
Reproduction steps =
Expected =
Actual =
Evidence đã che secret =
Tần suất =
Tác động =
Owner sửa =
Triage ngày / Phú, owner, tester =
Root cause / fix PR (Refs #bug) / regression test =
Build sẵn sàng retest =
Kết quả retest / regression / tester / evidence =
```

S1 là lỗi nghiêm trọng như mất dữ liệu hoặc vượt quyền. S2 chặn luồng chính
hay yêu cầu bắt buộc. S3 là lỗi có ảnh hưởng hẹp hơn và có thể có cách tránh.
S4 là lỗi nhỏ như trình bày/chữ. Mức severity đánh giá tác động. Priority
p0/p1 quyết định thứ tự sửa qua triage trong ngày.

Trình tự là New/Open → triage → Fixing → Ready for retest → Verified/Closed.
Ghi comment có ngày/build cho bước thiếu label. Ready for retest dùng
`qa:retest`. Fix PR ghi `Refs #bug` để tester quản lý đóng sau retest.
Nếu còn lỗi, giữ hoặc mở lại bug kèm evidence của commit mới.
S3/S4 để lại khi phát hành cần quyết định của Phú và tester, tác động, cách
tránh và ghi trong tự đánh giá theo Test Plan.

## Xác nhận baseline và tester chéo

```text
Issue / PR / commit đã review =
Người xác nhận =
Vai trò và phần case đã review =
Tester chéo được giao =
Ca còn thiếu hoặc cần sửa =
Thời điểm =
Link evidence/comment =
```

Khi ký nghiệm thu feature, thêm danh sách TC-ID đạt, bug đã xác nhận retest,
các regression đã chạy và build tích hợp. Khi ký RC, ghi cả SHA-256 gói nộp.
Dùng danh tính thật của từng người khi xác nhận.
