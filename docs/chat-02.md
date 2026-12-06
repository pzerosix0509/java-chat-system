# CHAT-02 — Ẩn tin, xóa lịch sử và tìm kiếm

Liên quan [issue #21](https://github.com/pzerosix0509/java-chat-system/issues/21).
Nhánh: `codex/chat-02`; nền tích hợp: `e0e1dcf`.

## Hành vi

- Chọn tin trong màn hình chat (Ctrl/Shift để chọn nhiều), bấm **Xóa tin đã chọn**,
  xác nhận. Chọn tối đa 100 tin đã gửi mỗi lần.
- **Xóa toàn bộ lịch sử** đặt mốc xóa cho riêng người đang đăng nhập. Tin gửi sau
  mốc vẫn hiển thị. Không xóa bản ghi `messages`, không thay đổi lịch sử đối phương.
- Khung tìm kiếm bên phải tìm chuỗi con, không phân biệt hoa/thường. Bỏ chọn
  **Tất cả chat riêng** để tìm trong hội thoại đang mở. Khoảng trắng trong chuỗi
  được giữ nguyên; `%`, `_`, dấu nháy không phải wildcard hoặc SQL.
- Kết quả có mã hội thoại, thời gian và toàn bộ nội dung tin làm ngữ cảnh.
  Bấm **Tải thêm kết quả** để tiếp tục; bấm đúp hoặc **Đi tới tin đã chọn** để
  mở hội thoại, tải lịch sử đến trang chứa tin và highlight. Khi tìm tin đã bị
  ẩn/xóa sau lúc search, UI báo không còn tìm thấy; không hiển thị dữ liệu cache cũ.
- History, sync và search đều loại tin đã hidden/clear/deleted. Tin đã ẩn vẫn
  dùng được làm cursor lịch sử, nhưng không xuất hiện trong dữ liệu trả về.
- Chỉ hỗ trợ tìm kiếm **direct chat**. Không tìm plaintext của nhóm E2EE trên
  server; tìm cục bộ nhóm E2EE chưa thuộc phần triển khai này.

## Protocol và dữ liệu

Các yêu cầu dùng danh tính từ socket/session, không nhận actor từ payload:

| Request | Payload | Kết quả |
| --- | --- | --- |
| `CHAT_HIDE` | `conversationId`, `messageIds` (1–100 số nguyên dương) | `ok: true` |
| `CHAT_CLEAR` | `conversationId` | `ok: true` |
| `CHAT_SEARCH` | `term`, `conversationId?`, `beforeMessageId?`, `limit?` (1–100, mặc định 20) | `messages`, `nextCursor?` |

Search trả các trường message như history: `messageId`, `conversationId`,
`senderId`, `clientMessageId`, `text`, `createdAt`. Thứ tự search là message ID
giảm dần. Cursor là ID cuối cùng **thực sự được trả về**, kể cả khi trang bị
rút ngắn để vừa giới hạn frame 64 KiB. Trang rỗng kết thúc phân trang.

Tái sử dụng `message_hidden_for` và `conversation_clear_markers`; không cần
migration mới. Hide kiểm tra toàn bộ batch trước khi ghi, cùng transaction
với authorization/membership. ID thuộc hội thoại khác làm rollback cả batch.
Clear/send dùng cùng thứ tự khóa với direct chat. Thời gian tin mới luôn lớn
hơn mốc clear để không vô tình ẩn tin gửi ngay sau clear.

Search dùng SQL tham số hóa và `strpos(lower(body_text), lower(?))`, cùng bộ
lọc hội thoại của `CHAT_LIST`: session còn hạn, tài khoản/role hợp lệ, membership
hai phía còn hiệu lực và không bị block. Với phạm vi một hội thoại, server
kiểm tra quyền trực tiếp và trả `FORBIDDEN` khi không có quyền.

## Kiểm tra tự động

- `DirectMessageValidationTest`: input null/rỗng, giới hạn batch/term/page,
  ID âm/0/overflow/khác kiểu; frame và cursor search.
- `ConversationPresenterTest`: jump qua nhiều trang, kết quả không tồn tại,
  hủy khi đổi hội thoại, lỗi tải không treo future và có thể thử lại.
- `DirectMessageIT`: PostgreSQL và TCP thật, ẩn một/nhiều/idempotent, đăng nhập
  lại, clear rồi gửi mới, A xóa nhưng B vẫn thấy, history/sync/search loại tin,
  tìm chuỗi đặc biệt, global/scoped search, cursor, membership và batch rollback.
- Integration đi qua `ChatClientChatGateway` và `ConversationPresenter` tìm
  tin cũ ngoài trang 20 tin hiện tại, jump đúng, rồi hide/clear và tải lại.

Lệnh chuẩn: `./mvnw -B -ntp verify`. Để chạy riêng integration direct chat,
đặt `CHATAPP_TEST_DB_URL`, `CHATAPP_TEST_DB_USERNAME`, `CHATAPP_TEST_DB_PASSWORD`
trỏ tới PostgreSQL **test độc lập**, rồi chạy:

```text
./mvnw -B -ntp -Ppostgres-it -Dit.test=DirectMessageIT test-compile failsafe:integration-test failsafe:verify
```

## Nghiệm thu còn cần người review/tester

Evidence local ngày 06/12/2026 (UTC+7), JDK 21, PostgreSQL 17.6 tạm tại
`127.0.0.1:55421`, schema riêng cho từng test:

- 196 unit test: Pass, không skip.
- 15 `DirectMessageIT`: Pass, không skip, PostgreSQL/TCP thật.
- Coverage gate theo profile `postgres-it`: Pass sau khi thu cả unit và
  integration trong cùng profile. Report: `target/site/jacoco/index.html`.
- JavaFX smoke: **Blocked** bởi Windows Application Control chặn
  `prism_d3d.dll` / `prism_sw.dll`; chưa có bằng chứng chạy UI thực tế.
- Các log local: `target/chat02-coverage.log`, `target/chat02-postgres.log`,
  `target/chat02-verify.log`. Đây là dev evidence, không phải QA sign-off.

Cập nhật kiểm tra ngày 06/12/2026: test
`clearHistorySurvivesFreshLoginWithoutDeletingPeerCopy` đã pass trên PostgreSQL
local `localhost:5432`, trong database test riêng đã được dọn sau khi chạy.
Test đóng socket cũ, đăng nhập mới, kiểm tra history/search scoped và global/sync
đều rỗng; đối phương vẫn thấy tin cũ, bảng messages không bị xóa; tin mới sau
clear xuất hiện bình thường. Tổng: 196 unit + 16 integration tests pass, coverage
gate pass. Log: `target/chat02-relogin-review.log`.

Kiểm thử tương tác UI vẫn Blocked: đã tìm thấy cửa sổ Java
`MyBrand - Đăng nhập`, nhưng Computer Use trả lỗi
`Computer Use was not approved to use java`. Chưa thực hiện thao tác UI và
chưa đánh dấu nghiệm thu chọn/xóa/highlight là Pass.

- Chạy UI thực tế: chọn đơn/nhiều, cancel/confirm, trạng thái lỗi, refresh,
  chuyển hội thoại trong lúc request đang chạy, scroll/highlight tin cũ.
- Đăng nhập hai tài khoản A/B, xóa ở A rồi relogin, đối chiếu B vẫn thấy; gửi
  thêm tin sau clear và kiểm tra hai bên.
- Review protocol mới với owner trước merge; kiểm tra CI trên PR.
- Tester độc lập ghi Pass/Fail/Blocked cùng build, dữ liệu và evidence. Chưa
  tự gắn `qa:passed` hay đóng issue dựa trên kiểm tra của người triển khai.
