# QA-00 — Bàn giao và xác nhận

Các issue dùng [ma trận](qa-00-requirements.csv), [case](qa-00-cases.csv),
[suite/fixture](qa-00-suites-and-data.md) và [mẫu execution/bug](qa-00-templates.md).
Bảng dưới làm điểm bắt đầu để người phụ trách dẫn link vào issue và ghi execution
trên đúng build. Những mục nghiệm thu ứng dụng phụ thuộc các feature đã tích hợp.

| Issue | Owner / tester | Entry | Chạy và ghi evidence | Exit |
|---|---|---|---|---|
| [QA-01 #32](https://github.com/pzerosix0509/java-chat-system/issues/32) | Phú / Văn | Socket, Auth, Chat, DB đã tích hợp, DB test và client harness sẵn | TC-QAQASRV-001, TC-QADATA, TC-QACORE02, TC-QACHAT, TC-QAPRES. Ghi JUnit, DB before/after, ACK/ID và thread baseline | Không mất/trùng tin đã ACK; không rò thread; CI chạy test thật |
| [QA-02 #33](https://github.com/pzerosix0509/java-chat-system/issues/33) | Hiếu / Phú | Build User/server, DB seed, ba client, khóa và SMTP/LLM test sẵn | TC-QAQAUSER-001 và mọi hàng U. Ghi actual, screenshot/log đã lọc; có client offline và thành viên bị loại | U1–U12 bắt buộc Pass và không có lỗi chặn luồng |
| [QA-03 #34](https://github.com/pzerosix0509/java-chat-system/issues/34) | Văn / Hiếu | Build Admin/server và DB mới; SQL/oracle stats sẵn | TC-QAQAADMIN-001 và mọi hàng A, TC-QADATA-001. Ghi import, SQL vs UI và kết quả quyền | A1–A9 bắt buộc Pass, số liệu đúng, không lỗi chặn quản trị/quyền |
| [QA-04 #37](https://github.com/pzerosix0509/java-chat-system/issues/37) | Phú / Văn; cả ba xác nhận | QA-01/02/03 có evidence, JAR/zip RC sẵn và SEC-03 đã rà quyền | TC-QARC-001. Full regression trên ba máy và xác nhận cùng commit/JAR | Ba xác nhận, mọi yêu cầu bắt buộc Pass, không còn S1/S2 |
| [REL-02 #39](https://github.com/pzerosix0509/java-chat-system/issues/39) | Văn / Hiếu | QA-04 đạt trên RC; JAR, báo cáo, video, Git và mẫu tự đánh giá sẵn | TC-QAREL-002. Giải nén gói nộp thực tế, chạy ngoài IDE, đối chiếu SHA và checklist | Bộ nộp, tự đánh giá và evidence đúng đề; đủ điều kiện đóng sprint |

[SEC-03 #31](https://github.com/pzerosix0509/java-chat-system/issues/31) dùng
TC-QARIGHTS-001 và [ma trận SEC-03, bug và evidence chi tiết](sec-03.md). [REL-01 #35](https://github.com/pzerosix0509/java-chat-system/issues/35)
bàn giao các JAR, cấu hình ngoài và hướng dẫn cho QA-04/REL-02.

## Trạng thái xác nhận

| Điều kiện của QA-00 | Người xác nhận | Trạng thái trong lần chuẩn bị baseline |
|---|---|---|
| Test Plan/ma trận/suite/mẫu đã có trong repo | Văn | Đã soạn; chờ review theo #41 |
| Review và đồng ý phân công chéo ở đúng build | Văn, Phú, Hiếu | Chờ xác nhận từng người |
| CORE-01 xác nhận môi trường trên ba máy và tooling/CI | Phú và tester Văn | Có evidence CI trên main; xác nhận ba máy và kết luận dependency còn chờ |
| Ghi evidence CI có test thật, fail rồi restore xanh | Phú/Văn | CI main và kiểm tra developer ghi trong evidence; review commit baseline sau khi đưa lên PR |
| Bằng chứng đã dùng mẫu/entry/exit trong các issue tiếp nhận | Từng owner QA/REL | Có tài liệu bàn giao; chưa có execution được từng owner xác nhận |
| Đóng QA-00 | Văn/reviewer nhóm | Chờ các xác nhận bắt buộc ở trên |

Checklist mốc baseline bao gồm Test Plan, 100% ma trận truy vết, smoke/regression,
dữ liệu tái tạo, mẫu, review ba người, evidence tooling và điểm bàn giao rõ.
Feature QA chạy theo sprint khi có build đủ điều kiện, dùng actual và evidence
thực tế. Sprint/release chỉ nghiệm thu sau full regression.
