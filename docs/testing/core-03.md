# CORE-03 — Phiên đăng nhập và kết nối

Một tài khoản có một phiên hiện hành, kể cả khi dùng User App và Admin App trên cùng máy. Đăng nhập thành công thay phiên trước sau khi transaction PostgreSQL commit. Đăng nhập thất bại giữ phiên cũ. Với DB đã cài AUTH-01, dừng server, sao lưu và chạy `script/migrations/003_single_session.sql` trước khi nâng cấp. Migration giữ phiên mở mới nhất trên tài khoản đang hoạt động và gán USER cho các phiên cũ chưa lưu role. Admin đăng nhập lại để nhận phiên ADMIN.

## Giao thức

| Request | Xử lý |
|---|---|
| AUTH_LOGIN, AUTH_REGISTER | Cấp token như AUTH-01 và gắn socket gửi request với phiên vừa cấp. |
| AUTH_RESUME | Nhận `sessionToken`, xác thực lại trạng thái trong DB, chuyển phiên sang socket mới và trả `userId`. |
| HEARTBEAT | Kiểm tra phiên của socket, cập nhật thời điểm hoạt động và trả object rỗng. |
| PRESENCE_LIST | Trả mảng `onlineFriends` với `userId`, `username` của bạn đang online được phép xem. |
| AUTH_LOGOUT | Thu hồi token và gỡ kết nối tương ứng. |

Server phát `PRESENCE_CHANGED` với `userId` và `online` cho bạn bè đủ điều kiện. Block theo một trong hai chiều ngăn chia sẻ presence. `SESSION_REPLACED` và `SESSION_REVOKED` kết thúc phiên phía client. Heartbeat mặc định 30 giây, timeout 120 giây. Khi mất mạng, client thử nối lại bằng token sau 1, 2, 4, 8 và 16 giây.

Handler nghiệp vụ đăng ký qua `MessageRouter.register`. Router kiểm tra phiên trước khi gọi handler và yêu cầu quyền ADMIN cho namespace `ADMIN_`. Handler cần biết người gửi gọi `router.authenticatedUserId(peer)`. Khi ADMIN-01 cập nhật `users.status` thành LOCKED hoặc DELETED, trigger PostgreSQL thu hồi phiên trong cùng transaction. Sau commit, LISTEN/NOTIFY báo server để ngắt socket. Mỗi request vẫn xác minh trạng thái trong DB, kể cả khi listener đang kết nối lại.

## Kiểm tra

1. Khởi động server với PostgreSQL và mở hai client A, B. Đăng nhập A rồi thử đăng nhập B sai mật khẩu. A vẫn mở được danh sách bạn online. Đăng nhập B đúng mật khẩu. A quay về login, B tiếp tục dùng được kể cả sau khi đóng A.
2. Đăng nhập bằng một tài khoản bạn bè khác và mở mục **Bạn bè**. Ngắt mạng của B, kiểm tra B biến mất sau timeout. Khôi phục mạng trong thời gian client còn thử lại. Nếu phiên còn hiệu lực, B xuất hiện đúng một lần.
3. Trên DB thử nghiệm, đổi trạng thái tài khoản B thành LOCKED trong khi B còn kết nối. B quay về login. Đổi lại ACTIVE và xác nhận phải đăng nhập lại.
4. Chạy `./mvnw -B clean verify` với các biến môi trường PostgreSQL của job CI. `AccountAuthIT` dùng server TCP, client và PostgreSQL thật để kiểm tra thay phiên, đăng nhập đồng thời, giới hạn role, khóa trên socket đang mở, migration, timeout/reconnect, số lần nhận event và quyền xem presence. `SessionLifecycleTest` và `HeartbeatTaskTest` kiểm tra mốc timeout và backoff.
