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
| TC-QACHATUI-002 / 008 | Validation & boundary | input null/blank không gửi; >4000 bị cắt; session user id được dùng cho sender |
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

## Blocked — cần #15/#11 trước khi xin QA

| ID | Case | Trạng thái |
|---|---|---|
| TC-QACHATUI-001 | Hai cửa sổ User chat trực tiếp, ACK/event/history không duplicate bubble | Blocked: server chưa có `CHAT_SEND` handler/event `CHAT_MESSAGE` |
| TC-QACHATUI-001 | Đóng/mở lại, tải nhiều trang, giữ scroll, tin đúng thứ tự | Blocked: cần schema/messages thật và conversation list từ #15 |
| TC-QACHATUI-001 | Error/retry với server thật, reconnect sau login | Blocked: CHAT-01/AUTH-01 chưa xong |
| TC-QACHATUI-001 | Không truy cập JavaFX từ reader thread | Đã có unit test executor; cần đo lại trên event thật của #15 |
| TC-QACHATUI-001 | Ảnh màn hình hai cửa sổ + evidence DB thật | Chưa có; không dùng mock làm bằng chứng nghiệm thu |

Khi #15/#11 vào `main`: chạy server + DB seed, đăng nhập 2 user, mở chat từ
friends/search qua `ChatController.openConversation(conversationId)`, gửi/ACK/
nhận/paging/jump, thử retry khi ngắt server, đổi tài khoản rồi kiểm tra socket
listener đã gỡ. Tester điền Pass/Fail/Blocked vào `qa-00-cases.csv`; dev không
tự gắn `qa:passed` hay đóng #16.

## Evidence bàn giao

- Branch `issue/user-02`, JDK `21.0.13.1+2`, Linux, Maven wrapper; commit hash
  và CI run được gắn trong PR (`Refs #16`).
- Log Surefire/Failsafe/JaCoCo trong `target/surefire-reports/`,
  `target/failsafe-reports/`, `target/site/jacoco/`.
- Thay đổi protocol (`CHAT_SEND` + DTO `Send`) cần @pzerosix0509 review trước khi
  merge vì #15 là owner chat server.
