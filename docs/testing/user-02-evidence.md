# USER-02 (#16) — QA evidence

Lượt kiểm thử ngày 06/12/2026, múi giờ Asia/Saigon. Code đã merge vào `main`
qua PR #56, commit merge `e58245d` (code `e7807ca`). Evidence dưới đây được
chạy lại trên `main` tại `e58245d` và ghi vào nhánh QA riêng.

> **Lưu ý vai trò QA:** toàn bộ lượt chạy do dev **Hiếu (@wrenevens)** thực hiện
> theo thống nhất với chủ dự án. Tester độc lập được phân công cho #16 là
> **Phú (@pzerosix0509)** nhưng **chưa xác nhận độc lập** lần chạy này. Việc gắn
> `qa:passed` và đóng #16 được thực hiện theo quyết định của chủ dự án, không
> thay thế quy ước tester độc lập.

## Phạm vi

`ChatController`, `MessageCell`, `chat.fxml`, `ConversationPresenter`,
`ChatClientChatGateway`, cùng luồng server `CHAT_SEND`/`CHAT_HISTORY`/`CHAT_SYNC`
của CHAT-01 mà USER-02 phụ thuộc. Hai case QA trong `qa-00-cases.csv`:
`TC-QACHATUI-001` (UI end-to-end) và `TC-QACHATUI-002` (Unit presenter/state).

## Môi trường

| Thành phần | Giá trị |
|---|---|
| OS | Linux x64, display thật `DISPLAY=:0` (không có Xvfb) |
| JDK | Temurin OpenJDK 21.0.13.1+2 LTS |
| Build | Maven Wrapper, JavaFX 21 |
| PostgreSQL | PostgreSQL 17 trong container `chatapp-db`, `127.0.0.1:5433` |
| DB integration | `core01_test` |
| DB seed DATA-01 | `data01_1b6688e45b_fresh` |
| Build/commit | `e58245d` (merge PR #56), code `e7807ca` |

## Lệnh đã chạy và kết quả

### 1. Traceability QA-00

```bash
python3 .github/scripts/verify_qa_plan.py
```

`QA-00 validation passed: 74 requirements, 32 issues, 64 cases, 5 smoke cases.`

### 2. PostgreSQL/DATA-01 acceptance (dependency của chat)

```bash
python3 .github/scripts/verify_database.py --keep-databases --output /tmp/opencode/data01-evidence
```

`EXIT=0`; **60 PASS, 0 FAIL**; DB seed tươi `data01_1b6688e45b_fresh`.

### 3. Build + unit test + PostgreSQL/socket integration

```bash
export CHATAPP_TEST_DB_URL='jdbc:postgresql://127.0.0.1:5433/core01_test'
export CHATAPP_TEST_DB_USERNAME='chat_app'
export CHATAPP_TEST_DB_PASSWORD=<từ container chatapp-db>
export CHATAPP_DATA01_DB_URL='jdbc:postgresql://127.0.0.1:5433/data01_1b6688e45b_fresh'
./mvnw -B -ntp clean verify
```

`EXIT=0`. Tổng hợp JUnit XML:

| Bộ | File | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| Surefire (unit) | 24 | 185 | 0 | 0 | 0 |
| Failsafe (integration) | 7 | 39 | 0 | 0 | 0 |

Các IT chạy với PostgreSQL và TCP client thật:

| Lớp IT | Tests |
|---|---|
| `DirectMessageIT` (ACK/event/history/retry/offline) | 12 |
| `AccountAuthIT` | 17 |
| `PostgresConfigIT` | 3 |
| `DbUtilIT` | 1 |
| `SeedDataIT` | 3 |
| `PingIT` | 2 |
| `SmtpMailGatewayIT` | 1 |

### 4. JavaFX UI smoke

```bash
./mvnw -B -ntp -Pui-smoke verify
```

`EXIT=0`, **BUILD SUCCESS**, `Quality gate OK: nonempty reports, zero skips,
coverage evidence present`. Kết quả: 185 unit + **3 `JavaFxBootstrapIT`** + 39 IT,
0 failure/error/skip. `JavaFxBootstrapIT` mở thật `UserApp.start()` và
`AdminApp.start()`, đồng thời load toàn bộ FXML qua `UserNavigator`, gồm
`UserRoute.CHAT` (khớp `ChatController.initialize`).

### 5. Config check

```bash
./mvnw -B -ntp -Pconfig-check exec:java
```

`Configuration OK: server=localhost:8888`, `EXIT=0`.

## Coverage (JaCoCo)

| Lớp | Line | Branch |
|---|---|---|
| Tổng dự án | 97.9% (851/869) | 92.7% (460/496) |
| `ConversationPresenter` | 97.2% (241/248) | 84.7% (122/144) |
| `ChatClientChatGateway` | 99.0% (101/102) | 96.8% (60/62) |
| `com.chatapp.server.DirectMessageHandler` | 100% (67/67) | 100% (42/42) |
| `com.chatapp.server.ChatService` | 100% (30/30) | 100% (26/26) |
| `MessageDao` | 100% (128/128) | 93.5% (58/62) |
| `ChatMessageView` | 100% (19/19) | 96.2% (25/26) |

## Đối chiếu tiêu chí chấp nhận

| Tiêu chí USER-02 | Evidence | Kết quả |
|---|---|---|
| Gửi/nhận trực tiếp, ACK/event/history cùng `messageId` chỉ tạo một bubble | `ConversationPresenterTest` (dedup, ACK/server id thắng), `DirectMessageIT` (TCP + PostgreSQL thật) | Pass |
| Retry dùng lại `clientMessageId`, không gửi trùng | `ConversationPresenterTest` pending→ACK→event→retry; `ChatClientChatGatewayTest` | Pass |
| Phân trang keyset ổn định, đúng thứ tự, đủ tin | `ConversationPresenterTest`, `ChatClientChatGatewayTest`, `DirectMessageIT` history | Pass |
| Chuyển hội thoại/logout không rò event, future được hoàn tất | `ConversationPresenterTest` đổi conversation/logout | Pass |
| Validation độ dài: `null/blank` không gửi, **>4000 bị từ chối, không cắt** | `ConversationPresenterTest` (gửi 5000 → không gọi gateway; 4000 → gửi đủ) | Pass |
| UI thao tác trên JavaFX thread, không treo | Presenter dùng `uiExecutor`; `JavaFxBootstrapIT` mở app/FXML thật | Pass |
| Hai cửa sổ chat thật, ngắt server rồi retry | `DirectMessageIT` (server/DB thật, nhiều client) + UI smoke; **chưa chụp ảnh hai cửa sổ thủ công** | Pass (tự động), thiếu ảnh thủ công |

## Artifact

- Log UI/unit/IT: `/tmp/opencode/qa-user02-ui.log` (BUILD SUCCESS, Quality gate OK).
- Log config: `/tmp/opencode/qa-user02-config.log`.
- DATA-01: `/tmp/opencode/data01-evidence/summary.json` (`data01_1b6688e45b_fresh`) và `/tmp/opencode/data01-run.log`.
- JUnit XML: `target/surefire-reports/`, `target/failsafe-reports/`.
- Coverage: `target/site/jacoco/jacoco.csv` và báo cáo HTML.

## Hạn chế

- Chưa có ảnh chụp hai cửa sổ chat thủ công; case “hai cửa sổ” được chứng minh
  bằng `DirectMessageIT` (nhiều client TCP + PostgreSQL thật), presenter test và
  UI smoke mở app/FXML thật.
- QA do dev thực hiện, chưa có xác nhận độc lập của tester Phú.
- Số liệu coverage và test lấy từ lần chạy trên `main` tại `e58245d`; nếu code
  thay đổi sau mốc này cần chạy lại.
