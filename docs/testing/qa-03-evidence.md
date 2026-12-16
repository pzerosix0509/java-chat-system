# QA-03 #34 — Kết quả kiểm chứng developer

Lượt nghiệm thu Admin dùng mã tại `2272cb0` cùng thay đổi QA-03, Windows x64, JDK 21, PostgreSQL 17.6 và thống kê UTC+7. Đây là bằng chứng developer để bàn giao kiểm thử chéo. Kết quả của Hiếu và CI GitHub được ghi theo bản tích hợp tương ứng.

## Acceptance trên bộ script đã import

Server TCP và JavaFX chạy với DB riêng được tạo từ thư mục `script/` copy độc lập. Bộ seed ban đầu có 22 bảng ứng dụng và 5 tài khoản, sau đó ca kiểm thử tạo thêm dữ liệu qua chức năng thật.

| Nhóm | Kết quả developer | Bằng chứng |
| --- | --- | --- |
| A1a–A1f và A2 | PASS ở lượt tự động. UI tạo tài khoản, người dùng đăng nhập, kiểm tra chi tiết, bạn bè và lịch sử. TCP kiểm cập nhật, hai loại trùng, enum, khóa/mở, đổi mật khẩu và xóa mềm. Dòng xóa mềm và lịch sử vẫn còn sau restart | `admin-acceptance.log`, `A1-users.png`, `A1-user-detail.png`, `A2-login-history.png` |
| A3a–A3d | PASS ở lượt tự động. Nhóm tạo bằng socket User xuất hiện ở Admin. Thành viên được cấp Admin nhóm hiện đúng sau refresh | `admin-acceptance.log`, `A3-members-and-admins.png` |
| A4a–A4d | PASS ở lượt tự động. Report của User được duyệt từ UI. Trạng thái `ACTIONED`, reviewer, thời điểm duyệt và tham chiếu tin còn trong DB. Account bị khóa mất phiên, gửi thêm tin bị từ chối và không ghi bản ghi | `admin-acceptance.log`, `A4-report-locked.png` |
| A5 và A7 | PASS ở lượt tự động. Đăng ký mới có tài khoản vừa tạo qua UI. An có 1 bạn trực tiếp và mạng hai cấp có 2 người | `admin-acceptance.log`, `A5-registrations.png`, `A7-friend-counts.png` |
| A6, A8 và A9 | PASS ở lượt tự động. 24 giá trị theo tháng khớp truy vấn SQL độc lập, năm trống đủ 12 số 0 ở mỗi chart. Một phiên và bốn tin tạo tổng hoạt động 5, retry cùng ID giữ nguyên, một người chat riêng và một nhóm | `admin-acceptance.log`, `A6-A9-charts.png`, `A6-A9-empty-year.png`, `A8-activity.png` |
| Quyền và log | PASS ở lượt tự động. Request Admin từ User và kết nối chưa xác thực bị từ chối, reviewer tự khai bị từ chối, log Java không chứa hai mật khẩu thử của ca | `admin-acceptance.log` |
| Cài DB sạch | PASS ở lượt tự động. Import độc lập, 22 bảng, role và tài khoản demo chạy được. DATA-01 kiểm seed tuần tự/đồng thời, schema và migration | `clean-import.log`, `data01.log`, `data01/summary.json` |

Các ảnh và log ở cột bằng chứng là đầu ra của lượt kiểm chứng cục bộ. [Hướng dẫn tạo lại bằng chứng](qa-03-admin-acceptance.md).

## Triển khai và rà soát mock

- Sửa xác thực offset ở handler Admin và xác thực kiểu dữ liệu, khoảng thời gian đảo ngược ở lịch sử đăng nhập. Các request sai nhận lỗi `VALIDATION`.
- Đồng bộ expected của ca import từ 19 lên 22 bảng theo schema hiện hành.
- Rà controller, service và FXML Admin ở bản tích hợp. Các màn quản lý người dùng, lịch sử, nhóm, spam, đăng ký, bạn bè, hoạt động và Dashboard đã đọc qua API/DAO dùng DB thật. Các tài khoản demo đến từ seed SQL của DB kiểm thử.

- Chỉnh thang số nguyên cho trục tung biểu đồ. Với tháng chỉ có một lượt đăng ký, UI hiển thị vạch 1.

## Gói release Windows

- Đóng gói bằng profile Maven `release` tại bản mã đang kiểm chứng. SHA-256 của ZIP là `39566bbddf7fa2f78294f26ec55afbc284014a5b342f49fa5ef27b98b394d6bb`.
- Import một DB riêng bằng `script/` của bộ nguồn rồi chạy bản ZIP từ thư mục giải nén. Smoke TCP qua JAR xác nhận đăng nhập Admin/User và nhận tin riêng/nhóm đúng qua ACK, event và lịch sử. Cả hai JAR client khởi động được bằng `--smoke`.
- Bằng chứng gồm `release-package.log`, `release-smoke.log`, `admin-startup.log` và `user-startup.log`.

## Quality gate và ký nghiệm thu

- QA-00 validator đạt 74 yêu cầu, 32 issue, 64 ca và 5 ca smoke.
- Bộ hồi quy tập trung đạt 10 unit test và 67 integration test, gồm ADMIN-01–05, đăng nhập, chat riêng, chat nhóm và quyền SEC-03. Lượt JavaFX smoke chạy riêng đạt 13 ca.
- Lệnh full verify trên môi trường Windows cục bộ dừng ở 7 ca GroupCrypto do thao tác tạo hard link bị từ chối bởi môi trường. Giữ log của lượt này trong hồ sơ. CI, coverage gate toàn repo và kiểm thử chéo cần kết quả trên bản tích hợp dùng để bàn giao.
- Ca TC-QAQAADMIN-001 có bằng chứng developer A1–A9 ở trên. QA độc lập, trạng thái các dependency và việc đóng #34 thuộc quy trình bàn giao QA-00.
