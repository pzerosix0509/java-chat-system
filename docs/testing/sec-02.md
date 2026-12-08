# SEC-02: triển khai và kiểm thử

Issue: #23. Base tích hợp: main sau PR #64 (`8cc896c`).
Chưa phải xác nhận QA độc lập; không tự đóng issue bằng tài liệu này.

## Cài đặt và sử dụng

1. Với DB hiện có, backup DB rồi chạy `script/migrations/007_group_crypto.sql` bằng tài khoản migration. Với DB mới, `script/install.sql` đã gồm schema mới. Cập nhật server và client cùng phiên bản.
2. Mỗi thành viên vào **Nhóm chat → Mở / tạo khóa**, đặt mật khẩu kho khóa tối thiểu 12 ký tự. Khóa riêng RSA-3072 nằm trong PKCS12 dưới `~/.chatapp/keys/<SHA256(host:port)>/<userId>/identity.p12`, chỉ chủ tài khoản hệ điều hành có quyền truy cập.
3. Chọn **Sao lưu khóa**, giữ mã khôi phục ở nơi riêng. Server chỉ giữ PKCS12 đã mã hóa bằng mã ngẫu nhiên 256 bit, fingerprint và revision. Bản sao lưu mới thay thế bản cũ.
4. Khi tạo nhóm, bật **Mã hóa đầu cuối**. Tất cả thành viên phải đăng ký public key trước. Nhóm plaintext hiện có vẫn dùng luồng cũ; không tự gắn nhãn mã hóa cho lịch sử plaintext.
5. Thêm/xóa/rời nhóm lập tức đổi membership revision và bật `rotation_pending`. Server chặn mọi tin mới cho đến khi admin online đã mở khóa phân phối phiên khóa mới. Client xử lý GROUP_CHANGED; mở/làm mới nhóm hoặc gửi lại cũng kiểm tra và hoàn tất rotation còn treo.
6. Đăng nhập lại: mở kho khóa bằng mật khẩu local. Mất file nhưng còn backup: nhập mã khôi phục và mật khẩu local mới; fingerprint phải khớp public key đã đăng ký. Mất cả file lẫn mã: không tạo danh tính thay thế âm thầm; không thể đọc lịch sử cũ.
7. Chuyển host/port dùng thư mục danh tính khác. Khôi phục từ backup của đúng server/tài khoản. Các seed crypto cũ không phải suite V1 và không được tự downgrade.

Chỉ thử TCP trực tiếp ở loopback. Khi triển khai qua mạng, cần kênh TLS/tunnel đã xác thực theo SEC-01 để bảo vệ session và lần tin cậy public key đầu tiên. E2EE nội dung không thay thế bảo mật transport.

## Hợp đồng và quyền

- `AES-256-GCM-V1`: key 32 byte, nonce 12 byte, tag 128 bit. AAD là groupId int64 + senderId int64 + keyVersion int32, big endian.
- `RSA-OAEP-SHA256-MGF1-SHA256`: RSA-3072, public SPKI DER, envelope 384 byte. Public key bất biến; fingerprint SHA-256 và TOFU được lưu tại client. Thay public key đã tin cậy bị từ chối.
- `KEY_REGISTER(publicKey)`, `KEY_GET_PUBLIC()`: đăng ký/đọc danh tính của chính phiên.
- `KEY_STATE(conversationId, afterUserId?)`: trạng thái và tối đa 40 public key thành viên, kèm revision; client kiểm tra consistency qua các trang.
- `KEY_STAGE(conversationId,keyVersion,membershipRevision,operationId,envelopes[])`: tối đa 40 envelope mỗi batch; staging hết hạn sau 10 phút.
- `GROUP_KEY_COMMIT`: cùng các trường expected version/revision/operationId; chỉ admin, recipient set phải đúng toàn bộ thành viên hiện tại. Commit envelope, current version và bỏ pending trong một transaction.
- `KEY_GET(conversationId,keyVersion)`: chỉ thành viên hiện tại có envelope cho phiên đó.
- `KEY_ALLOCATE_PREFIX`: cấp prefix 32 bit tăng dần, lưu DB theo group/version và gắn với sender. Client giữ counter 64 bit trong bộ nhớ; mỗi lần restart xin prefix mới. Unique index group/version/nonce là lớp chặn tái sử dụng cuối cùng.
- `CHAT_SEND` cho nhóm mã hóa: conversationId, clientMessageId, ciphertext/nonce Base64, algorithm, keyVersion. Không có text. HISTORY/SYNC/events trả cùng metadata và ciphertext.
- `KEY_BACKUP_GET/PUT`: opaque blob ≤32.000 byte, formatVersion=1, fingerprint và compare-and-swap revision.
- Mọi packet nằm trong giới hạn frame hiện tại 64 KiB. Không gửi AES key/private key/password/recovery code lên server.

Thành viên mới chỉ đọc từ phiên khóa sau khi được thêm. Người bị xóa mất quyền lấy envelope và lịch sử từ server ngay, nhưng không thể thu hồi dữ liệu/khóa cũ họ đã nhận. Thêm lại B sau khoảng v2/v3: B đọc v1 và v4 nếu có envelope, không đọc khoảng v2/v3. Promote admin không đổi membership hoặc làm mất khóa. Client không hiển thị plaintext khi GCM tag/suite/khóa không hợp lệ.

## Test tự động và kiểm tra độc lập

- `GroupCryptoTest`: đúng/sai khóa, tamper/AAD/nonce, giới hạn text, RSA suite, nonce đồng thời, mở lại PKCS12, restore, sai mã/fingerprint không ghi đè danh tính.
- `GroupCryptoClientTest`: batch roster >40, roster đổi giữa trang, TOFU mismatch, member không được rotate, downgrade bị chặn, retry giữ nguyên ciphertext.
- `GroupKeyValidationTest`: packet number/base64 và giới hạn batch/backup trước khi ghi DB.
- `GroupCryptoIT`: socket + PostgreSQL thật; ciphertext-only, offline/restart/rejoin gap, thêm/xóa/promote, pending/stale/nonce ownership, commit thiếu recipient, hai admin cạnh tranh, opaque backup/CAS, GROUP_CHANGED tự xoay khóa và gateway báo tamper.
- Regression: toàn bộ unit và các IT auth, direct/group chat, friendship, seed, pool, config, SMTP, ping.

Chạy CI chuẩn: `./mvnw -B -ntp clean verify`. PostgreSQL profile cần `CHATAPP_TEST_DB_URL` trỏ DB biệt lập `core01_test`, username/password SCRAM và `CHATAPP_DATA01_DB_URL` từ `verify_database.py --keep-databases`. UI Linux: `xvfb-run -a ./mvnw -B -ntp -Pui-smoke verify`.

QA UI cần kiểm tra trên hai client riêng: tạo/mở khóa, lưu recovery code, nhóm mã hóa gửi hai chiều, B offline rồi nhận lại, remove B/send/re-add B, promote C, đóng app/mở lại, khôi phục file trên thư mục khác, và hiển thị lỗi tamper. Không đánh dấu QA Pass chỉ dựa vào unit/mock.

## Evidence tự kiểm tra — 08/12/2026 (UTC+7)

| Phạm vi | Kết quả |
|---|---|
| Maven verify, JDK 21 / Windows | Pass lúc 10:30:14; 234 unit + 59 integration; 0 failure/error/skip |
| Coverage gate | Pass: từng class được gate đạt line ≥80%, branch ≥70%; đã thêm primitives, KeyManager, GroupKeyService/Handler và GroupCryptoClient |
| PostgreSQL thật | Cluster test riêng cổng 55423, SCRAM; không dùng DB ứng dụng của người dùng |
| Migration JDBC | Pass: fresh import có transaction; giữ dữ liệu của toàn bộ 19 bảng legacy; catalog fresh/upgrade bằng nhau; replay migration/schema giữ nguyên dữ liệu 22 bảng |
| UI JavaFX smoke | Blocked: Windows App Control chặn javafx_font.dll; 6 UI test không khởi tạo được font/toolkit đầy đủ |
| verify_database.py | Blocked: Python executable bị Windows App Control chặn; dùng kiểm tra JDBC nêu trên tại local. CI vẫn chạy script Python chuẩn |
| GitHub CI / QA độc lập | Chưa chạy cho nhánh này; chưa push, chưa gắn qa:passed hoặc đóng issue |
| Local checkout gốc | Hash của 13 file dirty/untracked ban đầu không đổi; triển khai trong worktree riêng |

Log local: `target/sec02-full-final.log`, `target/sec02-migration-audit.log`, `target/sec02-ui.log`; UI report được giữ riêng ở `target/sec02-ui-evidence/`, report Java/coverage tại `target/surefire-reports/`, `target/failsafe-reports/`, `target/site/jacoco/`.

Regression phát hiện và sửa trong quá trình test: CHAT_SYNC phải giải mã cùng luồng với history; nonce prefix phải đổi sau restart; tài khoản thành viên bị khóa không làm roster của các thành viên khác thất bại (tài khoản bị khóa vẫn bị thu hồi phiên).
