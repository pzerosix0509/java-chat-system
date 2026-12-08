# SEC-01 · Ai đọc được tin nhắn nhóm sau khi thành viên thay đổi?

Bản bàn giao thiết kế cho U12g, [issue #13](https://github.com/pzerosix0509/java-chat-system/issues/13). Phú phụ trách; Văn review dữ liệu và kiểm thử chéo, Hiếu review luồng nhóm/UI. [SEC-02 #23](https://github.com/pzerosix0509/java-chat-system/issues/23) triển khai các handler, giao diện, migration và kiểm thử tích hợp theo hợp đồng này.

| Thời điểm | Phú (admin) | Hiếu | Văn |
|---|---|---|---|
| Tạo nhóm, khóa v1 | Đọc v1 | Đọc v1 | Đọc v1 |
| Văn rời, Hiếu offline, khóa v2 | Đọc v2 | Lấy envelope v2 khi online | Giữ dữ liệu v1 đã nhận |
| Văn vào lại, khóa v3 | Đọc v3 | Đọc v3 | Đọc v1 và v3; v2 vẫn bị từ chối |

## Vòng đời khóa và quyền

```mermaid
sequenceDiagram
    participant A as Client admin
    participant S as Server và PostgreSQL
    participant H as Hiếu
    participant V as Văn
    A->>S: Tạo nhóm, danh sách thành viên, envelope v1 cho A/H/V
    S->>S: Commit nhóm và v1 trong một transaction
    A->>S: Xóa Văn, expectedVersion=1, envelope v2 cho A/H
    S->>S: Khóa dòng nhóm, kiểm tra quyền và commit v2
    A->>S: Tin mã hóa bằng v2
    H->>S: Online lại, KEY_GET v2
    S-->>H: Envelope của Hiếu; client mở bằng private key
    A->>S: Thêm lại Văn, expectedVersion=2, envelope v3 cho A/H/V
    S->>S: Commit v3
    V->>S: KEY_GET v2
    S-->>V: FORBIDDEN
    V->>S: KEY_GET v3
    S-->>V: Envelope của Văn
```

1. Mỗi tài khoản đăng ký một public key RSA-3072 (X.509 SPKI DER). Client giữ private key trong PKCS#12 có mật khẩu cục bộ. Server ràng buộc public key với tài khoản đã xác thực; client đối chiếu fingerprint SHA-256 của SPKI đã tin cậy. Đăng ký lần đầu dựa vào danh bạ khóa trên server qua kênh xác thực. Khi fingerprint đổi, dừng phân phối và yêu cầu xác minh. Identity mới sau khi mất khóa cần đăng ký lại có xác minh, xoay khóa các nhóm liên quan; giữ định danh khóa cũ cho lịch sử. TCP/JSON #10 chỉ định framing; khi triển khai ngoài loopback cần kênh có TLS và xác thực server cho đăng nhập, đăng ký khóa và khôi phục.
2. Khi tạo nhóm, client tạo AES-256 bằng bộ sinh khóa JCA và bọc **cùng một khóa** riêng cho từng thành viên, kể cả admin. RSA-OAEP dùng SHA-256, MGF1-SHA256 và label rỗng. Một envelope RSA-3072 dài 384 byte. Server giữ thuật toán, người nhận, phiên bản và bytes đã bọc. Phía nhận kiểm tra unwrap thành khóa AES 32 byte; trả lỗi nếu sai khóa hoặc dữ liệu hỏng.
3. Khi thêm hoặc xóa, admin sinh AES mới độc lập và gửi envelope cho đúng tập thành viên sau thay đổi. Server xác định admin từ session, khóa dòng nhóm, đối chiếu expectedVersion, fingerprint và tập người nhận với DB; từ chối trùng, thiếu hoặc thừa. Membership, envelope và version mới commit cùng nhau. Chỉ phát event sau commit. Gửi tin cũng phải khóa cùng dòng nhóm và kiểm tra phiên bản, membership trong transaction. Khi gặp STALE_VERSION, tải trạng thái mới; chỉ thành viên còn quyền mới mã hóa lại. Nếu mất ACK, đọc trạng thái và đối chiếu thao tác trước khi thử lại.
4. Thành viên được xin rời bất cứ lúc nào. Nếu không có admin online tạo khóa mới, server ghi trạng thái chờ xoay, thu quyền người rời và chặn gửi ngay; admin còn quyền hoàn tất đợt xoay trước khi gửi tiếp. Admin cuối muốn rời phải chuyển quyền cho một thành viên đang hoạt động hoặc đóng nhóm. Chuyển vai trò giữa hai người vẫn ở nhóm chỉ cập nhật quyền trong transaction. Nếu admin cũ đồng thời rời thì phải xoay khóa, người rời không được cấp envelope mới.
5. KEY_GET lấy userId từ session; yêu cầu tài khoản hoạt động, đang ở nhóm và có hàng envelope đúng (group, user, version). Danh sách lịch sử cũng lọc theo các phiên bản được cấp, kể cả sau khi vào lại. Các hàng envelope cũ được giữ khi cập nhật left_at. Thành viên offline đã có envelope từ lúc commit, có thể lấy sau. Server không thể thu hồi tin hoặc khóa người dùng đã lưu trước khi rời.

## Nội dung tin và chống trùng nonce

AES/GCM/NoPadding, nonce 12 byte, tag 128 bit nối cuối ciphertext. Suite mới mang tên `AES-256-GCM-V1`. AAD là 20 byte big-endian theo thứ tự conversationId (8), senderId (8), keyVersion (4). Server lấy senderId từ session; client kiểm tra tag trước khi hiển thị. Các số ID là số dương. Các trường nhị phân trong JSON dùng Base64 chuẩn; DB dùng BYTEA. Dữ liệu fixture DATA-01 cũ mang nhãn `AES-256-GCM` và giải mã theo định dạng gốc không AAD. Không thử lại bằng suite cũ khi xác thực V1 thất bại.

Nonce V1 gồm tiền tố 4 byte và bộ đếm 8 byte. Trước lượt gửi đầu tiên với mỗi khóa, client xin server cấp một tiền tố **mới cho tiến trình gửi**. Server cấp tăng dần, bền vững và không trùng trong (group, version). Client tăng bộ đếm nguyên tử cho từng lần mã hóa, bắt đầu từ 0; bỏ qua giá trị bị gián đoạn. Sau restart/restore luôn xin tiền tố khác. Khi hết miền bộ đếm phải cấp prefix mới; hết prefix phải xoay khóa. Khi DB phục hồi từ backup có nguy cơ lùi bộ cấp prefix, chặn gửi và xoay khóa trước khi mở lại. UNIQUE(group, version, nonce) cho tin mã hóa là lớp kiểm tra bổ sung. [Quy tắc nonce nhiều thiết bị, RFC 5116 §3.1](https://www.rfc-editor.org/rfc/rfc5116.html#section-3.1)

## Đổi máy và mã khôi phục

- **Bật sao lưu.** Client sinh 32 byte bằng SecureRandom, hiển thị Base64URL không padding (43 ký tự), yêu cầu người dùng lưu mã. Xuất bản PKCS#12 riêng gồm private key và certificate, bảo vệ cả private-key entry và container bằng mã này. Client upload file đã mã hóa, formatVersion và fingerprint vào tài khoản đã đăng nhập. Server không nhận mã, mật khẩu kho local hay private key rõ. Phạm vi bản đầu là một thiết bị hoạt động mỗi tài khoản; bản sao lưu chỉ cần chứa identity, vì ciphertext và envelope đã có trên server.
- **Khôi phục.** Đăng nhập → tải backup của chính mình → nhập mã tại client → kiểm tra toàn vẹn PKCS#12, fingerprint với khóa đã đăng ký và sự tương ứng public/private bằng thử wrap/unwrap một khóa ngẫu nhiên → xuất vào file tạm với mật khẩu local mới, mở kiểm chứng rồi thay file đích nguyên tử. Lỗi ở bất kỳ bước nào giữ nguyên kho hiện tại. Khi kích hoạt máy mới, vô hiệu hóa session máy cũ theo lifecycle AUTH/CORE và yêu cầu prefix mới; không phục hồi bộ đếm gửi từ backup.
- **Quên mã.** Còn máy cũ mở được kho thì sinh mã mới và thay backup bằng thao tác có kiểm tra revision. Mã cũ không mở được bản mới; các bản sao cũ đã tải vẫn có thể mở với mã cũ. Mất cả mã và kho cũ thì mật khẩu đăng nhập không khôi phục lịch sử. Không tự ghi đè public key khi đăng nhập ở máy mới.

## Packet và phần cần phối hợp

Ví dụ dưới đây dùng JSON một dòng theo [CORE-02](../core-02.md). Các chuỗi trong ngoặc nhọn là giá trị rút gọn. KEY_GET đã có DTO; các type còn lại là hợp đồng đề xuất cho Hiếu/Văn triển khai và review.

```jsonl
{"version":1,"type":"GROUP_KEY_COMMIT","requestId":"rotate-42","payload":{"conversationId":42,"expectedVersion":1,"removeUserId":3,"algorithm":"RSA-OAEP-SHA256-MGF1-SHA256","envelopes":[{"userId":1,"fingerprint":"<sha256>","wrappedKey":"<base64>"},{"userId":2,"fingerprint":"<sha256>","wrappedKey":"<base64>"}]}}
{"version":1,"type":"RESPONSE","requestId":"rotate-42","ok":true,"result":{"conversationId":42,"keyVersion":2}}
{"version":1,"type":"EVENT","event":"GROUP_KEY_CHANGED","payload":{"conversationId":42,"keyVersion":2}}
{"version":1,"type":"KEY_GET","requestId":"offline-1","payload":{"conversationId":42,"keyVersion":2}}
{"version":1,"type":"RESPONSE","requestId":"offline-1","ok":true,"result":{"keyVersion":2,"algorithm":"RSA-OAEP-SHA256-MGF1-SHA256","wrappedKey":"<base64>"}}
{"version":1,"type":"RESPONSE","requestId":"rejoin-1","ok":false,"error":{"code":"FORBIDDEN","message":"Không có quyền đọc phiên bản khóa này"}}
```

| Thao tác | Hợp đồng để tích hợp ở #22/#23 |
|---|---|
| GROUP_CREATE / GROUP_KEY_COMMIT | Create gửi tên, danh sách thành viên và tập envelope v1; server trả conversationId. Commit dùng đúng một thay đổi addUserId hoặc removeUserId và expectedVersion. Xung đột trả STALE_VERSION; tập người nhận sai trả INVALID_RECIPIENTS. |
| KEY_REGISTER / KEY_GET_PUBLIC | Ràng buộc user với public key DER, thuật toán và fingerprint. Lấy danh bạ theo tập thành viên, kiểm tra thay khóa trước commit. |
| KEY_ALLOCATE_PREFIX / CHAT_SEND | Cấp prefix theo group/version và người gửi đã xác thực; gửi ciphertext, nonce, algorithm và keyVersion. Phiên bản cũ bị từ chối; group chờ xoay trả ROTATION_PENDING. |
| KEY_BACKUP_PUT / KEY_BACKUP_GET | Gắn chủ sở hữu từ session, kiểm tra revision khi thay backup. Dữ liệu gồm formatVersion=1, publicKeyFingerprint, blob PKCS#12 Base64 và revision. Mã khôi phục chỉ nhập ở client. |

Giữ giới hạn packet 64 KiB của #10. Tập envelope lớn cần gửi theo các lô staging gắn cùng operationId, admin và expectedVersion. Chỉ commit sau khi server nhận đủ tất cả người nhận; staging hết hạn phải hủy. Một backup v1 chỉ chứa một identity RSA; client kiểm tra kích thước sau Base64 trước khi upload.

**Văn** đối chiếu migration ở #23. Dùng lại users.public_key, chat_groups.current_key_version, conversation_members, conversation_key_envelopes và messages. Phần bổ sung cần thiết gồm trạng thái chờ xoay, bộ cấp prefix theo group/version, ràng buộc nonce, backup một hàng/user (format, fingerprint, blob, revision), staging nếu dùng lô. Giữ dữ liệu seed cũ và đồng bộ script nộp bài. **Hiếu** review các trạng thái đang đổi khóa, offline, vào lại, đổi máy, mã sai và mất mã. **Phú** chịu trách nhiệm đặc tả packet, AAD, crypto và race giữa gửi tin với rotation.

## Kiểm chứng và nghiệm thu

Tại thư mục gốc, dùng JDK 21 kèm keytool:

```powershell
.\mvnw.cmd -B -ntp '-Dtest=GroupKeyDesignTest' test
```

| Kịch bản | Kết quả mong đợi | Bằng chứng |
|---|---|---|
| Thành viên v1 rời rồi vào lại ở v3 | Mở được v1, v3; khóa hai phiên bản đó đều không mở được v2 | Prototype JCA với RSA-3072 và AES thật |
| Hiếu offline khi cấp v2 | Envelope cấp trước mở được sau bằng private key Hiếu; khóa Văn mở thất bại | Prototype JCA |
| Đổi byte bản mã hoặc sai metadata phiên bản | GCM báo lỗi xác thực, không có plaintext trả ra | Prototype JCA |
| Restart, đổi máy, mã sai | Mã sai bị từ chối; mã đúng phục hồi identity sang PKCS#12 mới và mở được envelope cũ sau khi đọc lại file | Prototype JDK keytool và hai file kho khóa tạm |
| Gửi đồng thời với rotation, thiếu envelope, chuyển admin, hai admin commit | Một trạng thái hợp lệ sau commit/rollback; không có tin chấp nhận với khóa cũ sau commit | Review transaction với Văn; integration ở #23 |
| Vào lại rồi xin envelope v2, tráo backup, nonce sau restart, hỏng staging | Từ chối quyền v2; kho local nguyên vẹn khi backup sai; nonce không lặp; staging dở không kích hoạt version | Review matrix với Hiếu/Văn; acceptance ở #23 |

Kiểm thử trên dùng vật liệu khóa sinh mới trong thư mục tạm, không dùng tài khoản hay private key thật. Evidence chạy local ở target/surefire-reports; ca QA độc lập TC-QASEC01-001 thuộc [Test Plan](../testing/qa-00-test-plan.md). Review của Văn/Hiếu, PR, CI từ xa và xác nhận QA chờ sau khi chủ dự án duyệt bản local.

## Hợp đồng triển khai SEC-02

Bản triển khai dùng phương án trạng thái chuyển tiếp và staging nhiều batch (40 envelope/batch). Membership được commit cùng rotation_pending; commit khóa so sánh keyVersion và membershipRevision, rồi phát GROUP_CHANGED/KEY_CHANGED qua luồng đồng bộ của #22. Xem [giao thức, migration và test SEC-02](../testing/sec-02.md) cho tên trường và packet thực tế thay cho ví dụ đề xuất phía trên.
