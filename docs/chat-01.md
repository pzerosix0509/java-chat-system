# CHAT-01 — chat riêng bền vững (#15)

## Luồng và quyền

Server đăng ký `CHAT_OPEN`, `CHAT_LIST`, `CHAT_SEND`, `CHAT_HISTORY`, `CHAT_SYNC`.
Client dùng socket đã đăng nhập/resume; `senderId` trong payload không có tác dụng.
`CHAT_OPEN {userId}` nhận ID người cần chat và tạo hoặc trả lại cùng một hội thoại.
Không yêu cầu phải là bạn bè; không được chat chính mình, tài khoản không ACTIVE,
không có role USER, thành viên đã rời, hoặc có block ở bất kỳ chiều nào.

Mỗi transaction open/send/history khóa hai user theo ID tăng dần, xác minh session
USER chưa kết thúc/chưa quá 12 giờ, kiểm tra block, rồi khóa membership. Lock order
khớp BlockDao; session được xác minh lại sau khi chờ lock để chặn yêu cầu đã bị
thu hồi. Unique pair `(user_low_id,user_high_id)` tiếp tục là ràng buộc DB.
Việc khóa user làm các yêu cầu chung một user tuần tự; đây là lựa chọn đơn giản
cho quy mô đồ án, cần benchmark trước khi tăng tải lớn.

`send` commit trước ACK và trước push `CHAT_MESSAGE`. DB/commit lỗi trả DATABASE,
không có ACK thành công/event. Event là best effort; PostgreSQL là nguồn khôi phục,
không có queue tin nhắn trong RAM. Khi người nhận đăng nhập, sidebar đọc CHAT_LIST,
mở hội thoại tải CHAT_HISTORY. Sau reconnect, presenter chạy CHAT_SYNC từng trang
đến trang rỗng và gộp với event/ACK, kể cả khi event mới chạy trước catch-up.

## Migration

DB mới đã có schema cập nhật. DB đã chạy 001–004 cần dừng server rồi chạy 005:

```powershell
psql -h localhost -U chat_app -d chat_app_db -v ON_ERROR_STOP=1 -f script/migrations/005_direct_message_idempotency.sql
```

Hoặc nếu dùng container theo `docs/database-setup.md`:

```powershell
docker cp .\script\migrations\005_direct_message_idempotency.sql chatapp-postgres:/tmp/005_direct_message_idempotency.sql
docker exec chatapp-postgres psql -U chat_app -d chat_app_db -v ON_ERROR_STOP=1 -f /tmp/005_direct_message_idempotency.sql
```

Thay username bằng role PostgreSQL thực tế của máy. Migration chạy lại được,
không sửa nội dung/ID tin cũ. Tin cũ có key NULL. Unique index
`uq_messages_sender_client(sender_id,client_message_id)` chống trùng cho tin mới.
Dùng lại key với text hoặc conversation khác trả IDEMPOTENCY_CONFLICT.
Hai sender khác nhau được dùng cùng key; client gộp theo sender+client key hoặc server ID.

## Contract USER-02 (protocol v1, JSON UTF-8 mỗi dòng)

Các ví dụ giả định đã đăng nhập trên chính socket này. `requestId` nhận diện một
lần gọi; `clientMessageId` nhận diện một tin và giữ nguyên qua mọi lần retry.
ID bên dưới chỉ minh họa, phải lấy ID thật từ response.

```json
{"version":1,"type":"CHAT_OPEN","requestId":"open-1","payload":{"userId":12}}
{"version":1,"type":"RESPONSE","requestId":"open-1","ok":true,"result":{"conversationId":42}}
{"version":1,"type":"CHAT_SEND","requestId":"send-1","payload":{"conversationId":42,"clientMessageId":"02f66349-19ae-4248-9bb3-08785dfad4d0","text":"Xin chào"}}
{"version":1,"type":"RESPONSE","requestId":"send-1","ok":true,"result":{"messageId":501,"conversationId":42,"senderId":11,"clientMessageId":"02f66349-19ae-4248-9bb3-08785dfad4d0","text":"Xin chào","createdAt":"2026-12-05T15:00:00Z"}}
{"version":1,"type":"EVENT","event":"CHAT_MESSAGE","payload":{"messageId":501,"conversationId":42,"senderId":11,"clientMessageId":"02f66349-19ae-4248-9bb3-08785dfad4d0","text":"Xin chào","createdAt":"2026-12-05T15:00:00Z"}}
{"version":1,"type":"CHAT_HISTORY","requestId":"history-1","payload":{"conversationId":42,"beforeMessageId":501,"limit":20}}
{"version":1,"type":"CHAT_SYNC","requestId":"sync-1","payload":{"conversationId":42,"afterMessageId":501,"limit":100}}
{"version":1,"type":"CHAT_LIST","requestId":"list-1","payload":{"limit":100}}
```

- CHAT_LIST trả `conversations:[{conversationId,peerId,username}]`, tăng dần theo
  conversationId. Trang tiếp theo dùng `afterConversationId=nextCursor`.
- HISTORY/SYNC trả `messages:[{messageId,conversationId,senderId,clientMessageId,text,createdAt}]`
  và `nextCursor` nếu trang có dữ liệu. Mọi mảng tin đều tăng dần theo `(createdAt,messageId)`.
- HISTORY không có before lấy trang mới nhất; before loại trừ chính cursor.
  SYNC không có after bắt đầu từ tin đầu; after lấy tin mới hơn, loại trừ cursor.
- Cursor phải thuộc hội thoại; không tìm thấy hoặc thuộc nơi khác trả INVALID_CURSOR.
  Client dùng nextCursor, không lấy min/max ID để suy ra thứ tự thời gian.
- `limit` mặc định 20, cho phép 1–100. Trang có thể ngắn hơn limit vì giới hạn frame
  64 KiB; **tiếp tục đến trang rỗng**, không suy ra hết dữ liệu từ `size < limit`.
- Server đặt thời gian bằng clock hiện tại nhưng không nhỏ hơn timestamp cuối
  hội thoại trong lúc giữ khóa. Gửi đồng thời không chèn lùi sau cursor đã phát.
- Text không được blank/NUL, tối đa 4000 UTF-16 code units (Java String.length).
  Key 1–128 ký tự `[A-Za-z0-9_-]`. Server giữ nguyên text hợp lệ; UI báo lỗi nếu quá dài.
- Các lỗi: VALIDATION, INVALID_SESSION, FORBIDDEN, BLOCKED, INVALID_CURSOR,
  IDEMPOTENCY_CONFLICT, DATABASE. Không đưa nội dung SQL hay bearer token vào log.

## Kiểm tra thực tế

1. Chạy migration, server với config local, rồi mở hai User App ở hai terminal.
2. Đăng nhập A/B; A vào Tìm người, chọn B, bấm Chat. Gửi tin cả hai chiều.
   Sidebar cập nhật từ DB/event; click hội thoại để đọc. Tin có trạng thái SENT sau ACK.
3. Đóng app B, A gửi hơn 20 tin. Mở B và đăng nhập lại, chọn hội thoại trong Tin nhắn.
   Bấm **Tải tin cũ hơn** đến đủ dữ liệu; không lặp bubble.
4. Restart server, đợi app reconnect. Tin vẫn còn; gửi tiếp bình thường.
5. Ngắt kết nối khi gửi, chờ bubble FAILED, click bubble để retry cùng key.
   Dù ACK trước đó bị mất, DB và UI chỉ có một tin.
6. Thử block cả hai chiều, packet giả sender, người ngoài, session bị thu hồi,
   và user LOCKED/DELETED. Không gửi/đọc được và không có bản ghi mới.

```powershell
.\mvnw.cmd -Pserver '-Dapp.config=release/server.local.properties' compile exec:java
# Mỗi User App dùng một terminal khác
.\mvnw.cmd -Puser-ui javafx:run
```

Kiểm chứng SQL trên DB test:

```sql
SELECT sender_id, client_message_id, count(*)
FROM messages WHERE client_message_id IS NOT NULL
GROUP BY sender_id, client_message_id HAVING count(*) > 1;
SELECT message_id, sender_id, body_text, created_at
FROM messages WHERE conversation_id = 42 ORDER BY created_at, message_id;
```

## Test và nghiệm thu

`DirectMessageValidationTest` kiểm tra nội dung/key/kiểu dữ liệu/boundary.
`ConversationPresenterTest` kiểm tra gộp tin, cursor theo time+id, reconnect nhiều
trang, ACK/history trễ không lọt sang hội thoại khác, callback chạy qua UI executor.
`DirectMessageIT` dùng PostgreSQL và TCP thật, mỗi case có schema riêng:

| Case | Bằng chứng tự động |
|---|---|
| TC-QACHAT-001 | ACK có dữ liệu đã commit; sender giả bị bỏ; event nhận đúng nội dung |
| TC-QACHAT-002 | 25 tin offline còn sau restart + login; retry không sinh dòng mới |
| TC-QACHAT-003 | Outsider, block hai chiều, thành viên rời/thiếu, inactive, role/session sai bị chặn |
| Concurrent open/retry | 12 yêu cầu đồng thời: 1 conversation, 2 membership, 1 message |
| Concurrent send | 20 send hai chiều: đủ ACK và cursor commit tăng đơn điệu |
| Session race | Chặn send bằng row lock, thu hồi session rồi nhả lock: không ghi tin |
| Commit failure | Deferred constraint trigger làm commit fail: không row/event/ACK thành công |
| History | Timestamp trùng, ID không cùng thứ tự thời gian, insert giữa hai trang, cursor lạ |
| Frame boundary | 20 tin Unicode dài, sync/history nhiều trang vẫn đủ, không disconnect |
| Adapter | Client gateway dùng session thật, event/history giữ text, reconnect + sync |
| Migration | Dữ liệu cũ giữ nguyên, replay 005, unique index thực sự từ chối duplicate |

```powershell
# Set CHATAPP_TEST_DB_URL/USERNAME/PASSWORD cho DB test riêng,
# CHATAPP_DATA01_DB_URL do verify_database.py tạo, rồi:
.\mvnw.cmd -B -ntp clean verify
.\mvnw.cmd -B -ntp -Pui-smoke verify
```

PostgreSQL profile đo JaCoCo cho handler/service/DAO/adapter mới, gate >=80% line
và >=70% branch từng class; Failsafe được gắn agent như Surefire. Test report gate
bắt buộc DirectMessageIT có test thật và không skip. CI còn kiểm tra fresh schema,
upgrade legacy, replay migrations và negative quality gates.

Developer test không thay cho QA độc lập. Theo issue #15, Văn review backend/dữ liệu,
Hiếu kiểm tra UI tích hợp; chỉ đóng issue sau tích hợp và xác nhận reviewer/tester.

## Evidence developer — 05/12/2026 (UTC+7)

- Base: `origin/main` tại `0854d5a`; nhánh `codex/chat-01`.
- Windows, JDK Zulu 21.0.13.1 (JavaFX có sẵn), PostgreSQL 17.12 cách ly,
  Maven wrapper offline. Không sửa DB ứng dụng của người dùng.
- `-Pui-smoke clean verify`: 185 unit + 39 PostgreSQL/socket integration +
  3 JavaFX smoke; 0 failure/error/skip, BUILD SUCCESS.
- Sau chỉnh trạng thái READY khi catch-up kết thúc: 26 presenter regression test đạt.
- JaCoCo line/branch: DirectMessageHandler 100%/100%, server ChatService 100%/100%,
  MessageDao 100%/93.5%, client ChatService 100%/100%, ChatClientChatGateway 99%/96.8%,
  ConversationPresenter 97.2%/84.7%. Gate không giảm ngưỡng.
- `verify_qa_plan.py` đạt; schema bundle và canonical SQL/migration khớp;
  `git diff --check` sạch. CI chạy thêm toàn bộ migration/negative gate suite.
- QA độc lập: **Not run**. Các số trên là developer evidence, chưa phải qa:passed.
  Commit và CI URL được ghi tại PR liên kết #15.
