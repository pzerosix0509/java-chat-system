# USER-02 (#16) — Test cases & hướng dẫn kiểm tra

Phạm vi: `ChatController`, `MessageCell`, `chat.fxml`, `ConversationPresenter` và
adapter `ChatClientChatGateway`. Owner: @wrenevens. Reviewer: @pzerosix0509.
Tester kiểm tra chéo: @pzerosix0509 (không tự ký QA passed).

## Bổ sung từ CHAT-01 (#15)

Nhánh triển khai CHAT-01 đã nối server, sidebar hội thoại, nút Chat tại
Tìm người/Bạn bè/Online và catch-up sau reconnect. Contract và test thật nằm ở
[CHAT-01](../chat-01.md). Nội dung dưới đây là evidence tại thời điểm USER-02
ban đầu; các mục Blocked lịch sử không phải kết quả QA mới.

Regression mới: input quá 4000 **bị từ chối**, không tự cắt; cursor theo time+id;
ACK/history trễ không đi vào hội thoại vừa chuyển; client key được scoped theo sender.

## Trạng thái phụ thuộc (tại thời điểm USER-02 ban đầu)

- #12 (USER-01) đã có code trên `origin/main` nhưng issue vẫn mở chờ QA; shell,
  điều hướng và session UI dùng làm nền tảng ở đây.
- #15 (CHAT-01) và #11 (AUTH-01) **chưa merge**. Server chưa có handler
  `CHAT_SEND`, nên không thể nghiệm thu gửi/nhận thật, lịch sử DB hay reconnect.
- Phần làm được trước dependency: view-model thuần UI, hợp đồng gateway, adapter
  TCP/JSON theo DTO đã reserve, gắn FXML và unit/UI smoke test. Các case tích hợp
  bên dưới để **Blocked**, không báo Pass.

## Hợp đồng dùng trong adapter

Gửi tin (type mới, cần owner #15 review trước khi merge):

```json
{"version":1,"type":"CHAT_SEND","requestId":"CHAT_SEND-<uuid>",
 "payload":{"conversationId":42,"clientMessageId":"<uuid>","text":"hello"}}
```

ACK: `result.messageId`, `result.clientMessageId` (optional, fallback là id đã
gửi), `result.createdAt` (ISO-8601). Lịch sử dùng `CHAT_HISTORY` với
`beforeMessageId`/`limit`, trả `result.messages[]`. Event đẩy về có
`event: "CHAT_MESSAGE"`, payload là một row giống history (có thể bọc trong
`message`). Mọi kết quả/gọi lại UI đều đi qua `Platform::runLater`.

## Unit test (`clean verify`, Surefire)

| ID | Case | Kết quả assert |
|---|---|---|
| TC-QACHATUI-002 / 001 | ACK + event + history trùng ID | vẫn 1 bubble; messageId do server thắng; event cũ không ghi đè tin đã SENT |
| TC-QACHATUI-002 / 002 | Pending → ACK → event → retry | clientMessageId giữ nguyên khi retry; chỉ 1 request mới được gửi |
| TC-QACHATUI-002 / 003 | Phân trang keyset | cursor là messageId nhỏ nhất; page cũ prepend; page rỗng dừng request; row lạ/duplicate/null page được bỏ qua |
| TC-QACHATUI-002 / 004 | `jumpToMessage` | future đang chờ được tái dùng; tìm thấy trả index; đã exhausted trả -1 |
| TC-QACHATUI-002 / 005 | Lỗi gửi/tải | future lỗi, ACK null, gateway throw/null, message lỗi rỗng → FAILED/ERROR với fallback text |
| TC-QACHATUI-002 / 006 | UI executor bị trì hoãn | state giữ LOADING cho đến khi executor chạy; async không sửa UI list sớm |
| TC-QACHATUI-002 / 007 | Đổi conversation / logout | subscription cũ đóng, listener lỗi close vẫn detach; jump đang chờ complete(-1); event sau detach bị bỏ |
| TC-QACHATUI-002 / 008 | Validation & boundary | input null/blank không gửi; >4000 bị từ chối, không cắt; session user id được dùng cho sender |
| TC-QACHATUI-002 / 009 | Model helper | constructor default, `sameMessage`, `withState`, `acknowledged`, `normalize` đúng boundary |
| TC-QACHATUI-002 / 010 | Parse protocol | ACK thiếu id/messageId, history sai shape, event payload, timestamp hỏng → EPOCH |

Lệnh chạy (JDK 21 bắt buộc):

```bash
JAVA_HOME=/home/hieu/.jdks/jdk-21.0.13.1+2 ./mvnw -B -ntp clean verify
```

Kết quả developer: **152 unit tests, 0 failure/error/skip**; JaCoCo
`ConversationPresenter` 98.2% line / 89.3% branch, `ChatMessageView` 100%
line/branch; `Quality gate OK`. `python3 .github/scripts/verify_qa_plan.py`
cũng đạt (74 requirements, 32 issues, 64 cases).

## UI smoke (`-Pui-smoke`, Failsafe)

| ID | Case | Kết quả assert |
|---|---|---|
| TC-QACHATUI-001 / TC-USER-FXML-002 | `UserRoute.CHAT` load bằng `UserNavigator.createLoader` | root/controller không null, `ChatController.initialize` chạy không lỗi FXML |
| TC-USER-FXML-001 | `UserApp.start()` và `AdminApp.start()` | stage hiển thị, scene/root không null |

```bash
JAVA_HOME=/home/hieu/.jdks/jdk-21.0.13.1+2 ./mvnw -B -ntp -Pui-smoke verify
```

Kết quả developer: **3 IT tests, 0 failure/error/skip**, BUILD SUCCESS trên
máy có `DISPLAY` thật. CI chạy lệnh này với `xvfb-run -a`. Máy local không có
`xvfb-run` nên dùng display có sẵn; output có 2 warning JavaFX (unnamed module,
FXML API 26 trên runtime 21) nhưng không ảnh hưởng kết quả.

## Kết quả QA 06/12/2026

Các mục Blocked lịch sử ở trên đã được gỡ sau khi CHAT-01 (#15) và AUTH-01 (#11)
vào `main`. Lượt kiểm thử trên `main` tại `e58245d` (code `e7807ca`):

| ID | Case | Trạng thái | Evidence |
|---|---|---|---|
| TC-QACHATUI-001 | Gửi/nhận trực tiếp, ACK/event/history cùng ID không duplicate bubble | Pass | `DirectMessageIT` (TCP + PostgreSQL thật), `ConversationPresenterTest` |
| TC-QACHATUI-001 | Đóng/mở lại, tải nhiều trang, giữ scroll, tin đúng thứ tự | Pass | Presenter phân trang + `DirectMessageIT` history |
| TC-QACHATUI-001 | Error/retry với server thật, reconnect sau login | Pass | `DirectMessageIT` retry/offline, `ChatClientChatGatewayTest` |
| TC-QACHATUI-001 | Không truy cập JavaFX từ reader thread | Pass | Presenter `uiExecutor`; `JavaFxBootstrapIT` mở app/FXML thật |
| TC-QACHATUI-001 | Ảnh màn hình hai cửa sổ + evidence DB thật | Pass một phần | Có evidence DB/IT/UI smoke; **chưa có ảnh hai cửa sổ thủ công** |
| TC-QACHATUI-002 | Unit presenter/state: đảo ACK/event/history, trùng event, retry | Pass | `ConversationPresenterTest` 26+ case, `ChatClientChatGatewayTest` |

Tổng hợp: `clean verify` 185 unit + 39 IT, `-Pui-smoke` thêm 3 UI smoke; tất cả
0 failure/error/skip; coverage `ConversationPresenter` 97.2% line / 84.7% branch.
Chi tiết môi trường, lệnh và artifact xem [user-02-evidence.md](user-02-evidence.md).

> **Vai trò QA:** lượt chạy do dev Hiếu thực hiện theo thống nhất với chủ dự án;
> tester độc lập Phú (@pzerosix0509) chưa xác nhận lần chạy này. Vì vậy hai dòng
> `TC-QACHATUI-001/002` trong `qa-00-cases.csv` vẫn để `Not run` cho tester độc
> lập; kết quả dev QA được ghi ở [user-02-evidence.md](user-02-evidence.md).

## Evidence bàn giao

- Code đã merge vào `main` qua PR #56: merge `e58245d`, code `e7807ca`; CI 4/4
  job xanh trên Linux/Windows/macOS + PostgreSQL 17.
- QA lượt 06/12/2026: `clean verify` (185 unit + 39 IT) và `-Pui-smoke`
  (thêm 3 UI smoke) đều xanh, coverage gate đạt; chi tiết ở
  [user-02-evidence.md](user-02-evidence.md).
- Log Surefire/Failsafe/JaCoCo trong `target/surefire-reports/`,
  `target/failsafe-reports/`, `target/site/jacoco/`.
- Tester độc lập @pzerosix0509 chưa xác nhận; QA lần này do dev Hiếu thực hiện
  theo thống nhất với chủ dự án.
