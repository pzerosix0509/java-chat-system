# Java Chat System

Đồ án cuối kỳ môn Lập trình ứng dụng Java. Gồm hai client JavaFX (Admin/User)
và server TCP dùng PostgreSQL. UI hiện còn dữ liệu mẫu; backend được triển khai
theo các issue của sprint. CORE-01 (#8) cung cấp build, cấu hình và CI.

- **Admin** — quản lý người dùng, lịch sử đăng nhập, nhóm chat, spam, thống kê & biểu đồ.
- **User** — đăng ký/đăng nhập, bạn bè, chat 1-1, nhóm chat mã hóa, LLM gợi ý tin nhắn.

Stack đã chốt: **Temurin JDK 21 + JavaFX 21 + Maven Wrapper 3.9.16 +
PostgreSQL 17/JDBC/HikariCP + TCP/JSON/Jackson 2 + SLF4J/Logback +
Password4j Argon2id + Jakarta Mail/Angus + JUnit Jupiter 6**.

## Build và chạy (CORE-01)

Cài **Temurin JDK 21**, đặt `JAVA_HOME` và kiểm tra `java -version`.
Wrapper tự tải đúng Maven ở lần chạy đầu; không cần cài Maven hay JavaFX SDK riêng.
Chạy tại thư mục có `pom.xml` của project gốc:

```powershell
# Windows PowerShell — lệnh build chung của nhóm
.\mvnw.cmd -B -ntp clean verify

# Hai UI (hai terminal riêng)
.\mvnw.cmd -Padmin-ui javafx:run
.\mvnw.cmd -Puser-ui javafx:run

# Chẩn đoán cấu hình client, không cần database/SMTP/LLM
.\mvnw.cmd -Pconfig-check compile exec:java
```

macOS/Linux dùng `./mvnw` thay cho `.\mvnw.cmd`, cùng tham số.
Build chỉ lấy source từ `src/main` và test từ `src/test` của project gốc;
`12/`, các ZIP tham khảo và project Swing không thuộc build chính.

### Database PostgreSQL nhanh bằng Docker

Từ thư mục gốc, build image đã kèm schema rồi chạy container:

```bash
docker build -t chatapp-postgres ./database
docker run -d --name chatapp-db -p 5432:5432 \
  -e POSTGRES_PASSWORD='<mat-khau-dev>' \
  -v chatapp-pgdata:/var/lib/postgresql/data \
  chatapp-postgres
```

Image dùng `chat_app_db`/`chat_app` và import `database/sql/chat_app_schema.sql`
tự động ở lần đầu chạy. Chi tiết cách chạy bằng `psql`, migration và volume dữ liệu:
[`database/sql/README.md`](database/sql/README.md).

Server đọc thông tin PostgreSQL từ file riêng; không đưa secret vào client:

```powershell
Copy-Item release/server.example.properties release/server.local.properties
# Sửa db.username trong file; đặt mật khẩu ở môi trường riêng của terminal server.
$env:CHATAPP_DB_PASSWORD = '<mat-khau-database-cua-ban>'
.\mvnw.cmd -Pserver '-Dapp.config=release/server.local.properties' compile exec:java
.\mvnw.cmd -Pconfig-check '-Dapp.config=release/server.local.properties' '-Dexec.args=--connect-db' compile exec:java
```

Lệnh `server` mở TCP listener. Giữ terminal này chạy và mở terminal thứ hai
ở thư mục gốc để gửi PING và ECHO qua cùng một kết nối:

```powershell
.\mvnw.cmd '-Dapp.mainClass=com.chatapp.common.network.SocketClient' '-Dapp.config=release/server.local.properties' exec:java
```

Client in hai response: PONG và ECHO giữ nguyên chuỗi tiếng Việt, emoji và số.
Xem [protocol TCP, API client và cách đăng ký handler](docs/core-02.md).

Nhấn Ctrl+C ở terminal server để dừng. Lệnh `config-check --connect-db` thực hiện
`SELECT 1` thật trên database đã tạo, không tự tạo/import schema.
Bộ nộp DB mới/seed và migration nằm trong [`script/`](script/README.md).
Để cài PostgreSQL bằng Docker hoặc trực tiếp, import schema và kiểm tra kết nối Java,
xem [hướng dẫn chạy PostgreSQL local](docs/database-setup.md).
Connection factory JDBC và contract review xem [`DATA-01`](docs/data-01-contract.md).
Schema và hướng dẫn SQL nằm trong [`database/sql`](database/sql/README.md); phần
mềm và script dùng PostgreSQL 17, không phải MySQL.

Thứ tự cấu hình: **biến môi trường được hỗ trợ > file ngoài > resource mặc định**.
Chọn file bằng `-Dapp.config=...`, hoặc `CHATAPP_CONFIG`; nếu không chỉ định,
tìm `./config.properties` rồi `./release/config.properties`.
File chỉ định bị thiếu/sai sẽ báo lỗi, không tự dùng mặc định.
`-Dapp.config` được chuyển tiếp cả khi chạy `javafx:run`.

Windows có App Control chặn DLL JavaFX chưa ký: dùng runtime JavaFX được ký,
không tắt policy. Xem mục “Protected Windows” trong tài liệu CORE-01.
Máy phát triển này đã kiểm chứng cả Admin/User với ZuluFX 21.0.13.1.

Chi tiết phiên bản, API cấu hình, test UI, CI và minh chứng:
[`docs/core-01.md`](docs/core-01.md).

### Kiểm tra xác thực User và Admin (#11)

Giữ server chạy với PostgreSQL đã import schema. Mở User UI, đăng ký tài khoản,
đăng nhập bằng username hoặc email rồi đăng xuất. Với DB đã nạp dữ liệu demo,
dùng `demo_admin` trong Admin UI và `demo_an` trong User UI. Mật khẩu demo
được ghi trong [hướng dẫn dữ liệu mẫu](script/README.md). Đăng nhập chéo hai
ứng dụng hoặc dùng tài khoản `demo_locked` phải bị từ chối.

`AUTH_LOGIN` nhận `identifier`, `password` và `role` (mặc định `USER`).
`AUTH_REGISTER` luôn gán `USER`. Cả hai trả về `userId`, `username`, `fullName`,
`email`, `role` và `sessionToken`. `AUTH_LOGOUT` nhận `sessionToken` và kết thúc
phiên tương ứng. Phiên có thời hạn 12 giờ từ lúc cấp, được xác minh từ DB và
vẫn áp dụng cùng hạn sau khi khởi động lại server. Các handler cần danh tính
gọi `router.authenticatedUserId(peer)` trên socket đã xác thực. DB chỉ giữ giá trị băm rút gọn
của token trong `user_sessions.session_id`.

Đối chiếu `login_history.login_status` và `user_sessions.ended_at` trước và sau
logout. Bộ `AccountAuthIT` chạy qua socket và PostgreSQL với profile `postgres-it`
của CI, bao gồm tài khoản trùng, sai role, tài khoản bị khóa/xóa và phiên hết hạn.

CORE-03 giới hạn một phiên trên mỗi tài khoản. Đăng nhập thành công trên thiết bị mới
thu hồi phiên cũ. Với database từ phiên bản trước, áp dụng migration 003 trước khi
chạy server mới. [Hướng dẫn nâng cấp và kiểm tra bằng hai client](docs/testing/core-03.md).

---

## 1. Cấu trúc thư mục

```
java-chat-system/
├── src/
│   ├── main/
│   │   ├── java/com/chatapp/
│   │   │   ├── common/            # Dùng chung cho cả 2 phân hệ + server
│   │   │   │   ├── config/        # Đọc file cấu hình DB/server/LLM/email
│   │   │   │   ├── constant/      # Enum, hằng số
│   │   │   │   ├── model/         # Entity ánh xạ bảng CSDL
│   │   │   │   ├── dto/           # PageRequest, PageResult, ApiResponse
│   │   │   │   ├── util/          # DbUtil, PasswordUtil, EmailUtil, DateUtil...
│   │   │   │   ├── exception/     # AppException và các lớp con
│   │   │   │   ├── network/       # Protocol, Packet, ChatClient, listener, heartbeat
│   │   │   │   ├── security/      # Hash mật khẩu, AES/RSA, mã hóa nhóm, quản lý khóa
│   │   │   │   └── llm/           # Client/gợi ý LLM
│   │   │   ├── server/            # Chat server: router, presence, offline queue
│   │   │   ├── admin/             # Phân hệ quản trị (entry: AdminApp.java -> admin.jar)
│   │   │   │   ├── controller/    # 1 controller / màn hình
│   │   │   │   ├── dto/           # DTO cho bảng thống kê
│   │   │   │   ├── service/
│   │   │   │   ├── repository/    # DAO
│   │   │   │   └── component/     # ChartPane, FilterBar, SortableTableView
│   │   │   └── user/              # Phân hệ người dùng (entry: UserApp.java -> user.jar)
│   │   │       ├── controller/
│   │   │       ├── model/         # View model cho danh sách/chat
│   │   │       ├── service/
│   │   │       ├── repository/
│   │   │       ├── component/     # ChatBubble, ContactListItem, AvatarView...
│   │   │       └── util/          # Navigator, popup
│   │   └── resources/
│   │       ├── fxml/admin/        # 16 màn hình admin
│   │       ├── fxml/user/         # 18 màn hình user
│   │       ├── css/
│   │       ├── i18n/
│   │       ├── images/{avatars,icons}/
│   │       ├── config.properties  # cấu hình mặc định đóng gói trong jar
│   │       └── logback.xml
│   └── test/{java,resources}/
├── database/                      # Thiết kế CSDL + script PostgreSQL
│   ├── Dockerfile                 # PostgreSQL 17 + import schema khi khởi động
│   └── sql/chat_app_schema.sql    # Entrypoint psql cho các file schema/
├── script/                        # Theo yêu cầu nộp: script tạo CSDL
├── release/                       # Theo yêu cầu nộp: 2 jar + 1 file cấu hình
├── git/                           # Theo yêu cầu nộp: ảnh commit của từng thành viên
├── docs/                          # Báo cáo, thiết kế, screenshot, hướng dẫn
├── pom.xml
└── .gitignore
```

---

## 2. Ánh xạ màn hình → file

### Phân hệ Admin (`fxml/admin` + `admin/controller`)

| Chức năng | Controller | FXML |
|---|---|---|
| Đăng nhập admin | `AdminLoginController` | `admin_login.fxml` |
| Trang tổng hợp | `AdminDashboardController` | `admin_dashboard.fxml` |
| 1. Quản lý người dùng (lọc/sắp xếp, thêm/sửa/xóa, khóa/mở, đổi mk, lịch sử đăng nhập, bạn bè) | `UserManagementController`, `UserFormController`, `UserLoginHistoryController`, `UserFriendsController` | `user_management.fxml`, `user_form.fxml`, `user_login_history.fxml`, `user_friends.fxml` |
| 2. Lịch sử đăng nhập | `LoginHistoryController` | `login_history.fxml` |
| 3. Danh sách nhóm chat (thành viên/admin) | `GroupListController`, `GroupMembersController`, `GroupAdminsController` | `group_list.fxml`, `group_members.fxml`, `group_admins.fxml` |
| 4. Báo cáo spam | `SpamReportsController` | `spam_reports.fxml` |
| 5. Người dùng đăng ký mới theo khoảng thời gian | `NewUsersController` | `new_users.fxml` |
| 6. Biểu đồ đăng ký mới theo năm | `RegistrationChartController` | `registration_chart.fxml` |
| 7. Số lượng bạn bè (trực tiếp + bạn của bạn) | `FriendCountsController` | `friend_counts.fxml` |
| 8. Người dùng hoạt động theo khoảng thời gian | `ActiveUsersController` | `active_users.fxml` |
| 9. Biểu đồ người hoạt động theo năm | `ActivityChartController` | `activity_chart.fxml` |

### Phân hệ User (`fxml/user` + `user/controller`)

| Chức năng | Controller | FXML |
|---|---|---|
| 1. Đăng ký | `RegisterController` | `register.fxml` |
| 2. Cập nhật thông tin | `ProfileController` | `profile.fxml` |
| 3. Khởi tạo lại mật khẩu (gửi email) | `ForgotPasswordController` | `forgot_password.fxml` |
| 4. Đổi mật khẩu | `ChangePasswordController` | `change_password.fxml` |
| 5. Đăng nhập | `LoginController` | `login.fxml` |
| 6. Danh sách bạn bè (online/offline, kết bạn, hủy, block) | `FriendsController` | `friends.fxml` |
| 7. Yêu cầu kết bạn | `FriendRequestsController` | `friend_requests.fxml` |
| 8. Bạn bè online → chat/tạo nhóm | `OnlineFriendsController` | `online_friends.fxml` |
| 9. Tìm người (username/tên, ẩn người đã block mình) | `SearchUsersController` | `search_users.fxml` |
| 10. Báo cáo spam | `SpamReportController` | `spam_report.fxml` |
| 11. Chat (realtime/offline/history/xóa/tìm kiếm/LLM) | `ChatController`, `ChatSearchController`, `LlmAssistController` | `chat.fxml`, `chat_search.fxml`, `llm_assist.fxml` |
| 12. Nhóm chat (tạo/đổi tên/thêm/gán admin/xóa/chat/mã hóa) | `GroupListController`, `CreateGroupController`, `ChatController`, `GroupSettingsController` | `group_list.fxml`, `create_group.fxml`, `chat.fxml`, `group_settings.fxml` |

---

## 3. Quy ước nộp bài (theo đề)

- **Phiên bản 1 (20%)** — giao diện + CSDL: `src`, `script`, `git`, tập tin báo cáo.
- **Phiên bản 2 (80%)** — toàn bộ hệ thống: `src`, `release` (≥2 jar + 1 file cấu hình), `script`, `git`, báo cáo + báo cáo tự đánh giá.

Xem chi tiết nội dung báo cáo tại [`docs/README.md`](docs/README.md).

---

## 4. Ghi chú
- `release/config.properties` chỉ chứa cấu hình public cho client. Server dùng
  file `*.local.properties` riêng; không commit mật khẩu hoặc API key.
- `clean verify` hiện tạo JAR thư viện, chưa phải bộ JAR phát hành độc lập.
  Đóng gói `admin.jar`/`user.jar`/`server.jar` và launcher JavaFX thuộc #35.
- Không commit file build (`target/`), jar thật, hay ảnh chụp màn hình cá nhân vào `src/`.

## Quality gate (#41)

`./mvnw -B clean verify` runs unit tests and per-class coverage gates. With isolated `CHATAPP_TEST_DB_URL`, `CHATAPP_TEST_DB_USERNAME`, `CHATAPP_TEST_DB_PASSWORD` set, the same command also runs PostgreSQL Failsafe integration tests. Use database `core01_test`, never the demo DB. See [case matrix and evidence](docs/testing/core-01-test-cases.md). QA sign-off remains tester-owned.

### Rà quyền và transport trước release (#31)

Xem [bảng quyền, test âm và bằng chứng SEC-03](docs/testing/sec-03.md).
TCP plaintext chỉ chạy trên loopback. Khi chạy qua mạng, cấu hình
[TLS có xác thực server](docs/security/sec-03-transport.md) cho cả server và client.
