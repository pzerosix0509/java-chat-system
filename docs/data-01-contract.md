# DATA-01 và hợp đồng dữ liệu

Trạng thái review của owner CORE-02/AUTH-01/SEC-01 đang chờ xác nhận.
Văn đã chọn một public key hiện hành trên mỗi tài khoản và username/email
phân biệt hoa thường trong chat triển khai. Các quy ước dưới đây là đầu ra
DATA-01 đưa cho owner review trước khi merge.

## Enum và DTO

| Dữ liệu SQL | Giá trị |
|---|---|
| users.status | ACTIVE, LOCKED, DELETED |
| users.gender | MALE, FEMALE, OTHER, PREFER_NOT_TO_SAY |
| roles.role_code được seed | USER, ADMIN |
| conversations.conversation_type | DIRECT, GROUP |
| conversation_members.member_role | MEMBER, ADMIN |
| friend_requests.status | PENDING, ACCEPTED, REJECTED, CANCELLED |
| login_history.login_status | SUCCESS, FAILED, LOCKED |
| messages.message_type | TEXT, SYSTEM |
| spam_reports.status | OPEN, REVIEWED, DISMISSED, ACTIONED |
| llm_usage_logs.feature | REWRITE, SUGGEST_REPLY, OTHER |
| llm_usage_logs.status | SUCCESS, FAILED |

DTO public user trả userId, username, fullName và các trường profile theo quyền.
DTO public user không chứa password_hash. ADMIN cấp hệ thống được đọc qua
roles/user_roles. ADMIN trong nhóm được đọc qua conversation_members.
Các trường public key đi trong KEY DTO. Các cột loại bảng con có DEFAULT cố định;
DAO dùng INSERT có danh sách cột để tương thích các dòng tạo trước thay đổi.
CORE-02 sở hữu tên packet, namespace, version, requestId và cơ chế phân trang/lỗi.

Username/email dùng so sánh phân biệt hoa thường. UNIQUE hiện tại bảo vệ ghi đồng
thời. AUTH-01 phải thống nhất bước trim và giữ nguyên hoa thường khi tìm tài khoản.
Đăng ký gán USER trong transaction. Server lấy identity từ session đã xác thực.
Session credential và chính sách vô hiệu hóa sau restart cần AUTH-01/CORE-02 chốt.
Các cột started_at/last_seen_at/ended_at đủ cho timeout không hoạt động nếu chọn
phương án đó. Presence timeout và thời hạn session cần cấu hình độc lập.

## Thời gian và thống kê

Thời điểm dùng TIMESTAMPTZ. DbUtil đặt timezone UTC cho mỗi kết nối mới.
Java dùng Instant/OffsetDateTime và JSON ISO 8601 có offset, ưu tiên Z.
Ngày sinh dùng LocalDate/DATE. SQL seed dùng mốc UTC có Z.
Truy vấn khoảng thời gian dùng [from, to), bind PreparedStatement.
Sample báo cáo dùng UTC. Owner Admin cần xác nhận múi giờ chia tháng khi tích hợp.
app_open_count hiện là số session bắt đầu; nếu ứng dụng tái dùng session khi mở
lại, owner cần bổ sung sự kiện mở app trước nghiệm thu A8. A9 đếm user DISTINCT.

## Dữ liệu khóa và ranh giới SEC-01

Phương án SEC-01 để review, packet mẫu và prototype nằm trong
[thiết kế vòng đời khóa nhóm](design/sec-01-group-keys.md).

Phương án DATA-01 giữ một public key hiện hành trong users.public_key BYTEA,
thuật toán trong public_key_algorithm. Public key chưa thiết lập nhận NULL ở cả
hai cột. Java phải parse/validate public key và kiểm tra thuật toán được hỗ trợ.
Fixture chọn RSA-3072, public X.509 SPKI DER, private PKCS#8 DER, bọc khóa bằng
RSA-OAEP với SHA-256/MGF1-SHA256, label rỗng. Envelope key_algorithm là
RSA-OAEP-SHA256-MGF1-SHA256. Nội dung dùng AES-256-GCM, nonce 12 byte,
tag 128 bit nối ở cuối ciphertext theo Java Cipher. JSON vận chuyển byte bằng Base64.
Đây là lựa chọn fixture cần SEC-01 xác nhận khi chốt production contract.

key_version là phiên bản khóa nhóm, bắt đầu từ 1. current_key_version=0
đi kèm encryption_enabled=FALSE. PK envelope giữ một bản cho mỗi thành viên
và phiên bản. Server kiểm tra người nhận, trạng thái thành viên, quyền đọc lịch
sử và phiên bản khóa trước khi trả envelope. Thành viên mới đọc lịch sử đến đâu,
xoay khóa khi thêm/xóa thành viên, khôi phục private key có bảo vệ sau restart,
xác thực public key và nonce duy nhất giữa nhiều người gửi cần SEC-01 chốt.
Một public key hiện hành yêu cầu bảo vệ quy trình thay khóa; không tự ghi đè
khóa đã có khi client mất private key. Cơ chế private key của ứng dụng thuộc SEC-02.

## Quy tắc service và transaction

DB bảo đảm PK/FK/CHECK/UNIQUE. Service kiểm tra account ACTIVE, block, membership
đang hiệu lực, quyền admin, số thành viên ban đầu và quyền đọc/ẩn/report tin.
Chấp nhận lời mời, block+hủy bạn, tạo nhóm và xoay khóa dùng chung một connection
trong DbUtil.inTransaction. Khóa các dòng quyết định trạng thái khi thao tác có
thể đồng thời. Tin rõ tìm chuỗi con qua LIKE/ILIKE có escape và tham số bind;
TSVECTOR dành cho tìm theo từ. Tin mã hóa cần tìm sau khi client giải mã.
View bạn bè giả định luồng xóa tài khoản xử lý quan hệ bạn bè theo transaction.

## Điểm chờ xác nhận

| Owner | Đầu ra cần review | Trạng thái |
|---|---|---|
| CORE-02 | Enum/DTO, KEY namespace, UTC, session identity | Pending |
| AUTH-01 | Hash seed Argon2id, case-sensitive, timeout và credential | Pending integration |
| SEC-01 | Định dạng/thuật toán, private-key lifecycle, lịch sử và rotation | Pending |
| Reviewer DATA-01 | Schema/migration và ảnh hưởng DAO | Pending |
| Tester Duy Hiếu | Retest độc lập và qa:passed | Not run |

Các mục pending được chuyển cùng PR. Việc build/test local đạt chưa thay thế
xác nhận của owner và tester theo issue #9/#41.
