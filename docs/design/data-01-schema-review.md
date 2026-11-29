# Rà soát schema DATA-01

Nguồn duy nhất để sửa DDL là database/sql/schema/. Bộ nộp script/ giữ bản copy
và được verify_database.py đối chiếu. Rà soát dựa trên schema trước thay đổi ở
commit 22d21a4 và working tree DATA-01, bao gồm các sửa đổi ban đầu của Văn.

| Bảng | Vai trò theo đề | Số FK | Số CHECK |
|---|---|---|---|
| roles | USER/ADMIN cấp hệ thống | 0 | 0 |
| users | Hồ sơ A1, đăng ký U1, khóa/xóa và public key U12g | 0 | 4 |
| user_roles | Nối tài khoản và quyền hệ thống | 3 | 0 |
| password_reset_tokens | Hỗ trợ luồng reset U3 bằng token | 1 | 1 |
| login_history | A1e/A2, log đăng nhập U5 | 1 | 1 |
| user_sessions | Online U6/U8, activity A8/A9 | 1 | 1 |
| friendships | U6, A1f/A7, cặp ID nhỏ/lớn duy nhất | 2 | 1 |
| friend_requests | U7, một PENDING cho mỗi cặp | 2 | 2 |
| user_blocks | Block U6d và tìm kiếm U9 | 2 | 1 |
| conversations | Cha chung cho DIRECT/GROUP | 1 | 1 |
| direct_conversations | Chat riêng U11, một hội thoại cho mỗi cặp | 3 | 2 |
| chat_groups | A3/U12, tên và phiên bản khóa hiện tại | 2 | 2 |
| conversation_members | Thành viên/admin nhóm, thời điểm tham gia/rời | 3 | 2 |
| conversation_key_envelopes | Khóa nhóm được bọc theo thành viên/phiên bản | 1 | 1 |
| messages | U11/U12f, nội dung rõ hoặc mã hóa | 1 | 4 |
| message_hidden_for | Xóa một/vài dòng U11e theo từng user | 2 | 0 |
| conversation_clear_markers | Mốc xóa lịch sử U11d theo từng user | 1 | 0 |
| spam_reports | A4/U10 và kết quả review | 4 | 3 |
| llm_usage_logs | Metadata gọi LLM U11h | 3 | 2 |

Tổng 19 PK, 33 FK, 28 CHECK. Có 32 index khai báo riêng và 26 index hỗ trợ
PK/UNIQUE, tổng 58 index. FK phần lớn dùng RESTRICT để giữ lịch sử, các trường
tham chiếu tùy chọn đã chọn SET NULL giữ metadata khi đích bị xóa vật lý.
users dùng soft delete với CHECK trạng thái và deleted_at nhất quán.

Trigger set_updated_at áp dụng cho users, conversations và chat_groups.
View v_user_friend_counts tính bạn trực tiếp và cấp hai distinct, loại bản thân
và bạn trực tiếp khỏi cấp hai. Với An–Bình–Chi, An có kết quả 1,1,2.

## Thay đổi đã đưa vào schema và migration 002

- users có public_key và public_key_algorithm cùng NULL hoặc cùng có dữ liệu.
- Bảng con có conversation_type cố định và FK ghép tới cặp ID/loại duy nhất ở cha.
- Envelope yêu cầu key_version > 0.
- messages tách rõ tổ hợp cột tin rõ/tin mã hóa, tin mã hóa yêu cầu phiên bản dương.
- Username/email giữ UNIQUE phân biệt hoa thường theo quyết định của Văn.
- Session giữ started_at/last_seen_at/ended_at để AUTH chốt timeout không hoạt động.

## Các quy tắc cần chốt khi tích hợp

U3 trong đề yêu cầu mật khẩu ngẫu nhiên gửi email. Owner reset-password phải
thực hiện luồng này bằng hash trong users, hoặc thống nhất điều chỉnh với nhóm.
DDL token hỗ trợ thêm luồng token. Nếu chọn buộc đổi mật khẩu tạm ở lần đăng nhập
sau, owner sẽ đề xuất dữ liệu/migration cần thiết.

Các FK bảo đảm tham chiếu tồn tại. Service còn phải kiểm tra account ACTIVE,
membership còn hiệu lực, quyền admin, block, số người lúc tạo nhóm và report đúng
tin/người gửi. Các luồng nhiều bảng cần transaction và kiểm soát concurrent writes.
FK subtype bảo đảm loại khớp; transaction tạo hội thoại phải tạo đủ bảng con và
members trước khi commit. Tìm chuỗi con cần DAO dùng LIKE/ILIKE phù hợp với đề.
TSVECTOR/GIN hỗ trợ tìm theo từ trên body_text. Nhóm mã hóa cần tìm sau giải mã.

Các mục dữ liệu có điều kiện được ghi trong docs/data-01-contract.md để owner
quyết định trước khi thêm migration. Đếm lượt mở app dựa trên session cần khớp
vòng đời app. View bạn bè cần transaction dọn quan hệ khi soft-delete user.
Nếu giữ quan hệ với người đã xóa, owner thống kê cần thống nhất lọc view.
Ràng buộc responded_at của friend_requests có thể siết sau khi chốt trạng thái
hủy tự động và dữ liệu cũ với SOCIAL owner.

Test catalog, trigger, các trường hợp sai dữ liệu, nâng cấp và dữ liệu mã hóa
được mô tả trong docs/testing/data-01-test-cases.md. Owner review và tester độc
lập đang chờ xác nhận theo issue.
