# QA-03 #34 — Nghiệm thu Admin và bộ dữ liệu sạch

## Build và dữ liệu

Dùng cùng một bản build Server, Admin và User. Ghi SHA của commit hoặc SHA-256 gói release, OS, JDK 21, PostgreSQL 17, mốc chạy và múi giờ. Các ca thống kê A5–A9 dùng UTC+7. Dùng DB test riêng có mật khẩu ngoài Git.

1. Copy riêng thư mục `script/` ra đường dẫn có khoảng trắng. Tạo database rỗng theo `script/README.md`, đặt tên `qa03_acceptance` hoặc một tên riêng có tiền tố `qa03_`.
2. Chạy `psql -X -v ON_ERROR_STOP=1 -d qa03_acceptance -f "<đường dẫn>/install.sql"` từ thư mục làm việc khác. Kiểm tra mã thoát 0, 22 bảng ứng dụng trong `public`, 5 tài khoản demo, role và đối tượng schema hiện hành.
3. Kiểm chứng việc import, seed replay và migration bằng `python .github/scripts/verify_database.py --keep-databases --output <thư-mục-evidence>`. Chạy seed replay trên fixture sạch trước khi thay đổi dữ liệu nghiệp vụ. Lưu `summary.json` và log psql.
4. Chạy ca JavaFX/TCP bên dưới với database đã import ở bước 2. Ca chạy dùng server TCP thực và thao tác trên DB test. Dựng một database mới cho lần chạy tiếp theo.

## Chạy ca tự động

Đặt `CHATAPP_QA03_DB_URL` là JDBC URL loopback của database QA mới, `CHATAPP_TEST_DB_USERNAME` và `CHATAPP_TEST_DB_PASSWORD` là thông tin kết nối. Đặt thêm `QA03_EVIDENCE` nếu cần ghi ảnh JavaFX vào thư mục riêng. Trên Linux có thể chạy Maven qua `xvfb-run -a`. Ca được chọn tường minh để dùng fixture và JavaFX riêng khỏi các suite mặc định.

~~~powershell
.\mvnw.cmd -B -ntp test-compile failsafe:integration-test failsafe:verify "-Dit.test=QaAdminAcceptance"
~~~

Dùng database được cấu hình cho suite integration hiện hành để chạy các ca quyền và nghiệp vụ chuyên sâu. Chạy smoke JavaFX trong lượt Maven riêng để tránh chia sẻ trạng thái phiên JavaFX với các ca headless.

~~~powershell
.\mvnw.cmd -B -ntp test-compile surefire:test failsafe:integration-test failsafe:verify "-Dtest=AdminRulesTest,AdminSpamReportsTest,GroupAdminDaoTest,StatisticsDaoTest,StatisticsServiceTest" "-Dit.test=AccountAuthIT,DirectMessageIT,FriendshipIT,GroupChatIT,SecurityAuditIT"
.\mvnw.cmd -B -ntp -Pui-smoke test-compile failsafe:integration-test failsafe:verify "-Dit.test=JavaFxBootstrapIT"
~~~

Chạy `clean verify -Prelease` và các bước kiểm tra theo CI để ghi nhận quality gate. Lưu kết quả riêng cho build, coverage và acceptance. Chạy `verify_qa_plan.py` sau khi sửa danh mục case.

## Ma trận A1–A9

| Yêu cầu | Kịch bản trên UI | Expected / SQL đối chiếu | TC-ID và bằng chứng |
| --- | --- | --- | --- |
| A1a | Tìm theo họ tên, username và trạng thái. Chọn họ tên/ngày tạo theo hai chiều | Tập kết quả khớp `users` và thứ tự của lựa chọn; xem trường hồ sơ | TC-QAADMIN-001. Ảnh A1-users và truy vấn |
| A1b | Tạo, sửa hồ sơ, xác nhận xóa mềm. Khởi động lại server | Username/email trùng bị từ chối riêng. Cập nhật bền vững, có `DELETED` và `deleted_at`, giữ `login_history` | TC-QAADMIN-001/003. Ảnh tạo/sửa và SQL sau restart |
| A1c | Khóa một User đang dùng app, mở khóa rồi đăng nhập lại | `users.status` đúng và phiên cũ kết thúc. Kiểm tra khóa có hạn/hết hạn theo hợp đồng | TC-QAADMIN-001, TC-QARIGHTS-001. Log TCP và SQL `user_sessions` |
| A1d | Admin đặt lại mật khẩu rồi thử đăng nhập bằng mật khẩu cũ và mới | Cũ bị từ chối, mới đăng nhập được. `password_hash` có dạng hash, log sạch | TC-QAADMIN-001/003. Bằng chứng đã che thông tin đăng nhập |
| A1e/A1f/A2 | Chọn chi tiết tài khoản rồi mở Lịch sử đăng nhập toàn hệ thống. Đổi chiều và chọn khoảng ngày | Lịch sử cá nhân/toàn hệ thống khớp `login_history`. Username, họ tên và thời điểm đúng. Bạn bè khớp `friendships` | TC-QAADMIN-002. Ảnh A1-user-detail và A2-login-history |
| A3a–A3d | Tạo nhóm bằng User. Tìm tên, sort tên/ngày. Thêm, xóa hoặc cấp Admin nhóm, làm mới chi tiết | Nhóm đúng theo `chat_groups`. Hai bảng thành viên/Admin nhóm đúng theo dòng `conversation_members` còn hiệu lực | TC-QAADMIN-004. Ảnh A3-members-and-admins và GroupChatIT |
| A4a–A4d | Tạo report bằng User. Sort thời gian/username, lọc ngày/tên. Duyệt khóa hoặc không khóa | Report khớp `spam_reports`. Duyệt lưu reviewer từ phiên Admin, giữ evidence; khóa thu hồi ngay phiên đang chat | TC-QAADMIN-005/TC-QARIGHTS-001. Ảnh A4-report-locked và DirectMessageIT |
| A5a–A5b | Chọn khoảng ngày đăng ký, lọc tên, sort họ tên hoặc ngày tạo | Ngày bắt đầu được tính. Mốc đầu ngày sau ngày kết thúc thuộc ngoài khoảng. Đối chiếu `users.created_at` | TC-QASTATS-001. Ảnh A5-registrations và FriendshipIT |
| A6 | Đổi năm của biểu đồ đăng ký | Mỗi tháng bằng số User đủ phạm vi có `users.created_at` trong tháng. Đủ T1–T12, năm trống toàn 0 | TC-QASTATS-001/004/005. SQL và ảnh A6-A9-charts |
| A7a–A7c | Lọc theo tên và số bạn trực tiếp với =, <, >. Sort tên/ngày tạo | Đếm người khác nhau trong mạng hai cấp, loại bản thân. Fixture An–Bình–Chi cho An 1 bạn trực tiếp và 2 kết nối | TC-QASTATS-002. Ảnh A7-friend-counts và FriendshipIT |
| A8a–A8c | Lọc khoảng ngày, tên, tổng hoạt động. Sort tên/ngày, làm mới sau khi User gửi tin | Một phiên + hai tin riêng cùng người + hai tin cùng nhóm cho 1 lượt mở, 1 người, 1 nhóm, tổng 5. Retry cùng ID giữ nguyên | TC-QASTATS-003/005. Ảnh A8-activity và GroupChatIT |
| A9 | Đổi năm của biểu đồ hoạt động | Mỗi tháng đếm distinct user có phiên User bắt đầu trong tháng. Phiên qua nửa đêm thuộc ngày bắt đầu; năm trống đủ 12 số 0 | TC-QASTATS-004/005. SQL, ảnh A6-A9-charts và GroupChatIT |
| Quyền và DB sạch | Gửi request quản trị từ kết nối chưa xác thực hoặc phiên User trên server test. Import standalone và chạy demo | Request bị từ chối phía server. Ghi DB trước/sau để chứng minh không phát sinh thay đổi. Import/seed ổn định | TC-QAADMIN-003, TC-QARIGHTS-001, TC-QADATA-001, TC-QAQAADMIN-001 |

Với A6/A9, đối chiếu **từng tháng** bằng khoảng `[đầu tháng, đầu tháng kế tiếp)` tính theo UTC+7. Với A8/A7, chốt mẫu tính tay trước lượt chạy. Dùng `qa-00-templates.md` để ghi build, expected, actual và bằng chứng. Văn chuẩn bị dữ liệu và tổng hợp. Hiếu ghi xác nhận độc lập. Ca tổng QA-03 chỉ đạt khi mọi yêu cầu bắt buộc, dependency, CI và review đã đạt.
