# Thiết kế CSDL ứng dụng chat

**Hệ quản trị:** PostgreSQL 17 (schema chạy được từ 16+), UTF-8. Cần extension
`pgcrypto` cho `gen_random_uuid()`; script dùng `TIMESTAMPTZ`, `BYTEA`, `TSVECTOR`
và `GENERATED ... AS IDENTITY`, không dùng cú pháp MySQL. Chạy bằng `psql`.

## 1. Phạm vi thiết kế

Thành viên mới có thể làm theo [hướng dẫn chạy DB từ đầu](../../docs/database-setup.md)
để cài PostgreSQL, import schema, cấu hình Java và chạy integration test trên DB riêng.

Cả phân hệ quản trị và phân hệ người dùng dùng chung một CSDL. Không tạo hai bộ bảng riêng vì cả hai cùng đọc/ghi người dùng, bạn bè, nhóm và tin nhắn. Script có `roles`/`user_roles` với hai vai trò mặc định USER và ADMIN; quyền cụ thể vẫn phải được kiểm tra ở tầng Java/service.

## 2. Nhóm bảng và chức năng

| Nhóm | Bảng | Mục đích |
|---|---|---|
| Tài khoản | `users` | Hồ sơ, email, mật khẩu đã hash, trạng thái ACTIVE/LOCKED/DELETED |
| Phân quyền hệ thống | `roles`, `user_roles` | Phân quyền USER/ADMIN cho hai phân hệ; tách biệt admin nhóm chat |
| Khôi phục mật khẩu | `password_reset_tokens` | Token dùng một lần, có hạn sử dụng; không lưu token thô |
| Đăng nhập | `login_history`, `user_sessions` | Nhật ký đăng nhập và phiên/heartbeat để suy ra online |
| Quan hệ bạn bè | `friend_requests`, `friendships`, `user_blocks` | Yêu cầu kết bạn, quan hệ bạn bè không phân biệt chiều, chặn người dùng |
| Hội thoại | `conversations`, `direct_conversations`, `chat_groups` | Hội thoại chung; phân biệt chat 1-1 và nhóm |
| Thành viên | `conversation_members` | Thành viên, vai trò MEMBER/ADMIN, thời điểm tham gia/rời nhóm |
| Tin nhắn | `messages` | Tin nhắn thường hoặc ciphertext, có chỉ mục theo hội thoại/thời gian |
| Xóa lịch sử | `message_hidden_for`, `conversation_clear_markers` | Ẩn một/vài tin hoặc xóa lịch sử riêng cho người dùng hiện tại |
| Mã hóa nhóm | `conversation_key_envelopes` | Bản khóa nhóm đã mã hóa riêng cho từng thành viên và từng phiên bản khóa |
| Báo cáo spam | `spam_reports` | Người báo cáo, người bị báo cáo, tin nhắn liên quan, trạng thái xử lý |
| LLM | `llm_usage_logs` | Ghi nhận lượt dùng/tokens, không mặc định lưu nội dung chat riêng tư |

## 3. Quan hệ chính

- `users` 1-N `login_history`, `user_sessions`, `friend_requests`, `spam_reports`; N-N `roles` qua `user_roles`.
- `friendships` nối hai người bằng cặp `user_low_id < user_high_id`; do đó một tình bạn chỉ được lưu một lần.
- `conversations` là bảng cha. Mỗi hội thoại thuộc loại `DIRECT` hoặc `GROUP`.
- `direct_conversations` lưu cặp người dùng duy nhất cho chat 1-1; `chat_groups` lưu tên và cấu hình mã hóa của nhóm.
- `conversation_members` nối người dùng với hội thoại và lưu vai trò/quãng thời gian tham gia.
- `messages` tham chiếu cặp `(conversation_id, sender_id)` trong `conversation_members`, để người gửi phải từng là thành viên hội thoại.
- `conversation_key_envelopes` lưu khóa phiên bản cho từng thành viên; khóa riêng không lưu ở dạng rõ.

## 4. Các quy ước nghiệp vụ quan trọng

1. **Mật khẩu:** Java tạo hash bằng Argon2id hoặc bcrypt. Không dùng MD5/SHA-1 và không lưu mật khẩu rõ.
2. **Khôi phục mật khẩu:** thiết kế dùng token một lần gửi qua email rồi đặt mật khẩu mới. Cách này an toàn hơn gửi mật khẩu ngẫu nhiên qua email. Nếu đề bài bắt buộc gửi mật khẩu tạm, chỉ lưu hash của mật khẩu tạm và buộc đổi ngay lần đăng nhập kế tiếp.
3. **Xóa tài khoản:** dùng soft delete (`status='DELETED'`, `deleted_at`) để không phá vỡ khóa ngoại và lịch sử chat. Khi xóa cần chấm dứt session và xử lý quan hệ bạn bè/yêu cầu kết bạn trong transaction.
4. **Online/offline:** không nên lưu một cột `is_online` cố định. Client heartbeat cập nhật `user_sessions.last_seen_at`; ví dụ coi online nếu có session chưa kết thúc và heartbeat trong 2 phút gần nhất. Ngưỡng này có thể cấu hình.
5. **Bạn bè:** cặp bạn bè được chuẩn hóa theo ID nhỏ/lớn. Khi chấp nhận yêu cầu, insert vào `friendships` và cập nhật `friend_requests` trong cùng transaction.
6. **Chặn:** khi A chặn B, thêm `(A,B)` vào `user_blocks`, xóa tình bạn nếu có và hủy yêu cầu đang chờ giữa hai người. Khi tìm kiếm/kết bạn, phải kiểm tra block ở cả hai chiều.
7. **Xóa tin nhắn/lịch sử:** mặc định hai bảng xóa lịch sử chỉ ẩn ở tài khoản đang thao tác, không xóa bản sao phía người còn lại. Nếu cần “thu hồi cho mọi người”, bổ sung nghiệp vụ riêng trên `messages.deleted_at` và giới hạn quyền/thời gian thu hồi.
8. **Mã hóa nhóm:** việc mã hóa/giải mã thực hiện phía client. Server chỉ lưu ciphertext, nonce, thuật toán, phiên bản khóa và key envelope. Khi thêm/xóa thành viên, phải xoay khóa và phân phối khóa mới cho thành viên còn lại. Người đã nhận khóa cũ vẫn có thể đọc dữ liệu cũ mà họ đã có; không thể thu hồi bí mật đã được tải về thiết bị. Do server không thấy nội dung rõ, không thể FULLTEXT-search tin nhắn E2EE; client phải giải mã và tìm kiếm cục bộ (hoặc chấp nhận thiết kế searchable-encryption phức tạp hơn).
9. **Số bạn của bạn:** view `v_user_friend_counts` tính số bạn trực tiếp và số người ở cấp bạn-của-bạn (distinct, loại chính người đó và bạn trực tiếp). Cột `network_size_including_friends_of_friends` là tổng hai cấp, không đếm trùng.
10. **Thống kê hoạt động:** truy vấn mẫu định nghĩa `app_open_count` là số phiên bắt đầu trong khoảng; `people_chatted_with` là số người chat trực tiếp phân biệt; `groups_chatted_in` là số nhóm có tin nhắn trong khoảng; `activity_count = app_open_count + messages_sent`. Có thể đổi công thức theo định nghĩa KPI của giảng viên.
11. **LLM:** không cần lưu toàn bộ prompt/response để thực hiện chức năng. Nếu cần audit, chỉ lưu metadata/token; nếu lưu nội dung, cần chính sách riêng về quyền riêng tư và thời hạn lưu.

## 5. Cấu trúc script và cách chạy

Schema được tách theo dependency và thứ tự triển khai:

| File | Nội dung |
|---|---|
| `schema/00_database.sql` | Tạo extension/hàm cần thiết (chạy sau khi database `chat_app_db` đã tồn tại) |
| `schema/10_users_auth.sql` | Người dùng, role, reset password, login/session |
| `schema/20_social.sql` | Bạn bè, yêu cầu kết bạn, block |
| `schema/30_conversations.sql` | Conversation, direct chat, group, members, key envelope |
| `schema/40_messages.sql` | Messages và xóa lịch sử theo user |
| `schema/50_reports_and_llm.sql` | Spam report và LLM audit |
| `schema/60_views.sql` | View phục vụ thống kê |

PostgreSQL không có `CREATE DATABASE IF NOT EXISTS` và lệnh `CREATE DATABASE` không nằm trong transaction. Nếu không dùng Docker (mục 6), tạo database một lần từ database `postgres` rồi kết nối vào `chat_app_db`:

```bash
psql -h localhost -U postgres -c "CREATE DATABASE chat_app_db OWNER chat_app;"
```

Sau đó chạy toàn bộ schema bằng `psql`:

```bash
psql -h localhost -U chat_app -d chat_app_db -f chat_app_schema.sql
```

Hoặc trong phiên `psql` đang kết nối tới `chat_app_db`:

```text
\i chat_app_schema.sql
```

`chat_app_schema.sql` dùng `\ir` để include các file theo đường dẫn của chính nó, nên chạy được từ mọi thư mục; `\set ON_ERROR_STOP on` giúp dừng ngay khi có lỗi. Có thể chạy từng file theo thứ tự số. Chạy lại DDL giữ dữ liệu đã có; để nâng cấp cấu trúc bảng đang tồn tại, chạy migration phù hợp với phiên bản nguồn.

Nếu database cũ đã được tạo trước khi bổ sung ngữ cảnh LLM, chạy một lần `migrations/001_add_llm_usage_context.sql` bằng `psql -f`. Không chạy migration này trên database mới vì các cột và khóa ngoại đã có sẵn trong `schema/50_reports_and_llm.sql`.

Kết nối Java bằng JDBC (`jdbc:postgresql://localhost:5432/chat_app_db`, driver `org.postgresql.Driver`) và dùng `PreparedStatement` cho mọi tham số. Các câu SQL nghiệp vụ nên đặt trong repository/DAO, không trộn vào DDL.

## 6. Chạy database nhanh bằng Docker

Từ thư mục gốc của project:

```bash
docker build -t chatapp-postgres ./database
docker run -d --name chatapp-db -p 5432:5432 \
  -e POSTGRES_PASSWORD='<mat-khau-dev>' \
  -v chatapp-pgdata:/var/lib/postgresql/data \
  chatapp-postgres

docker exec chatapp-db pg_isready -U chat_app -d chat_app_db
```

`Dockerfile` đặt sẵn `POSTGRES_DB=chat_app_db`, `POSTGRES_USER=chat_app` và copy `sql/` vào `/docker-entrypoint-initdb.d/`: schema được import tự động ở lần đầu khởi động. Chỉ chạy init khi volume còn trống; nếu muốn tạo lại schema từ đầu, xóa container/volume rồi chạy lại. Đây là cấu hình dev, không dùng mật khẩu này cho production. Client/server kết nối qua `jdbc:postgresql://localhost:5432/chat_app_db` với user `chat_app` và mật khẩu đã truyền qua biến môi trường.

## 7. Những điểm tầng Java phải kiểm tra

- Tài khoản có `status='ACTIVE'` trước khi đăng nhập, gửi tin hoặc tạo quan hệ; kiểm tra role ADMIN cho API quản trị.
- Chỉ admin nhóm mới được cấp quyền admin/xóa thành viên; nếu quy định môn học yêu cầu, chỉ admin mới được thêm thành viên.
- Người gửi tin phải đang là thành viên còn hiệu lực (`left_at IS NULL`).
- Người nhận lời mời kết bạn không bị block và chưa là bạn.
- Khi đăng ký, gán role USER; chỉ cấp role ADMIN bằng luồng được bảo vệ hoặc bootstrap thủ công. Khi tạo nhóm phải có người tạo + ít nhất một thành viên khác.
- Khi người dùng bị khóa, chấm dứt các session đang hoạt động.
- Khi report spam, xác minh reporter và người bị report có liên quan đến hội thoại/tin nhắn đó.
- Thao tác nhiều bảng (accept friend request, block, tạo nhóm, đổi khóa) phải nằm trong transaction.

## DATA-01

Bộ script nộp độc lập, seed, quy trình DB mới và nâng cấp DB cũ nằm tại
[script/README](../../script/README.md). Các lựa chọn enum/DTO/UTC/public key
và mục chờ owner review nằm tại [contract DATA-01](../../docs/data-01-contract.md).
Migration 002 thêm public key, ràng buộc phiên bản khóa/nội dung tin và loại
hội thoại của bảng con. Migration chỉ dùng sau khi đã xác định schema nguồn.
DbUtil nhận DatabaseConfig ở server, cấp Connection qua HikariCP, đặt UTC và
cung cấp inTransaction. DAO bind tất cả dữ liệu bằng PreparedStatement, đóng
statement/result/connection bằng try-with-resources. Các DAO cùng transaction
phải dùng connection được truyền vào.
