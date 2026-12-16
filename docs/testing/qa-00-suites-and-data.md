# QA-00 — Suite và test data

## Suite

| Suite | Khi chạy | Case và điều kiện |
|---|---|---|
| Baseline hạ tầng | Trước khi bàn giao công cụ và khi thay đổi schema/build | TC-QACORE01-001–002, TC-QADATA-001–003 và TC-QASEC01-001 khi có prototype |
| Smoke | Sau mỗi build ứng dụng đủ các module tương ứng | TC-QASMOKE-001–004 và TC-QAGROUP-002. Log lỗi/ngừng ở feature đang chặn và ghi Blocked cho case phụ thuộc |
| Full regression | Trước RC và trước bộ nộp, trên cùng build hoặc chạy lại khi build đổi | Mọi case có suite regression, kèm baseline và smoke hiện hành. Tổng hợp kết quả ở TC-QAQAUSER-001, TC-QAQAADMIN-001, TC-QARC-001 và TC-QAREL-002 |

JavaFX startup trong CI kiểm tra FXML/entrypoint. Smoke nghiệp vụ yêu cầu
server thật, User/Admin login, lịch sử trực tiếp, nhóm và quyền server.
Với build chưa có chức năng hoặc bị chặn dependency, ghi Blocked và issue.
Không coi JavaFX startup hay callback giả là smoke nghiệp vụ đạt.

Thứ tự regression là chuẩn bị build và DB mới → baseline/smoke → server/DB →
User/Admin → quyền và bảo mật → JAR/config → tổng duyệt ba máy → bộ nộp.
Chạy theo thứ tự bước trong từng case và phục hồi DB test nếu ca kế tiếp đòi
trạng thái ban đầu. Với lỗi sửa giữa RC, chạy lại ca lỗi, regression trong phạm vi
ảnh hưởng và smoke trên bản mới. Khi thay đổi ảnh hưởng nhiều luồng, chạy full
regression lại. Ghi các luồng đã chạy theo từng lần trên commit/JAR thực tế.

## Dữ liệu và cách tái tạo

Tạo DB biệt lập cho từng lượt. [Script DATA-01](../../script/README.md) cài schema
và seed. Lấy ID theo username và conversation ID từ DB; ghi seed/build trong
execution, tránh dùng ID cứng. Mỗi ca thay đổi trạng thái dùng DB mới, snapshot
hoặc các tài khoản mang hậu tố run riêng. Sau ca, dừng client/server test và
dọn DB do lượt chạy đó tạo. Mật khẩu demo lấy từ README của script/; token,
mật khẩu mới, SMTP password và LLM key được che khỏi kết quả chia sẻ.

| Data ID | Chuẩn bị và oracle |
|---|---|
| QA_CONFIG | JDK 21, wrapper và profile theo CORE-01. Tạo hai cấu hình riêng với cổng/URL khác nhau; dùng service PostgreSQL test, không dùng DB demo. Ghi kết quả của từng máy. |
| QA_DB | Dùng runner DATA-01 để tạo fresh, include, legacy và rollback. Fixture legacy từ commit 22d21a4 trong src/test/resources/data01. Catalog hiện hành có 22 bảng ứng dụng; đối chiếu FK, CHECK, index và trigger theo bộ kiểm tra DATA-01. Seed replay giữ fingerprint. |
| QA_SOCKET | Chạy server ứng viên với file ngoài và cổng test. Client thật hoặc harness dùng packet được tài liệu CORE-02 quy định. Tách mỗi kết nối, gắn requestId khác nhau, dùng packet hợp lệ/sai type/sai version/JSON lỗi. |
| QA_AUTH | Dùng demo_admin, demo_an, demo_locked từ seed và tạo User mới có username/email riêng. Tạo tài khoản DELETED qua Admin/fixture kiểm thử. Kiểm tra session ở ngay trước/đúng/sau điểm hết hạn bằng Clock trong unit; integration dùng timeout thử được mô tả và đợi theo trạng thái server. |
| QA_CHAT | Dùng demo_an và demo_binh trong chat trực tiếp. Gửi chuỗi có run ID và thứ tự 1–3; giữ clientMessageId của lần retry. Giữ ACK, event ID, thứ tự và bản ghi DB trước/sau. Thêm đủ tin để đi qua ít nhất hai trang; thêm một tin chứa %, _ và dấu nháy. |
| QA_SOCIAL | Dùng A/B/C mới hoặc reset DB. Mỗi ca tạo tình trạng ban đầu riêng, A/B là bạn cho ca block, chưa là bạn cho ca request. Với accept đồng thời, gửi hai yêu cầu cùng lúc rồi so sánh count friendship và trạng thái request. |
| QA_RIGHTS | Dùng A là admin nhóm, B là member, C ngoài nhóm hoặc đã bị loại, thêm Admin hệ thống và User thường. Tạo các session active/expired cùng tài khoản LOCKED. Lưu trạng thái DB trước; xác minh số và nội dung các dòng sau request bị từ chối. |
| QA_CRYPTO | Fixture DATA-01 trong src/test/resources/data01 có khóa demo công khai và envelope phiên bản 1/2 cho test SQL/JUnit. Acceptance SEC-02 tạo nhóm trên client thật, cấp private key cục bộ của ba tài khoản thử và dùng chức năng tích hợp để thay membership. Ghi phiên bản envelope/ciphertext, giữ các giá trị bí mật ngoài log. Dữ liệu được phép sau restart phải đọc được. |
| QA_SMTP | Dùng hộp thư thử nghiệm nhận được email và cấu hình SMTP hợp lệ ngoài repo. Ghi thời điểm/subject hoặc ID đã che dữ liệu. Ca lỗi dùng cấu hình test sai hoặc ngắt mạng có kiểm soát; khôi phục config sau ca. Nếu không được cấp môi trường SMTP thật, ca acceptance là Blocked. |
| QA_ADMIN | Nạp seed DATA-01. Đăng nhập demo_admin và tạo user/nhóm riêng bằng UI để kiểm persistence. Ghi truy vấn SQL và kết quả trước/sau để đối chiếu tên, ngày, role, khóa và số liệu. |
| QA_GROUP | Ba client A/B/C từ seed hoặc tài khoản test riêng, A là admin nhóm. Chạy nhóm thường cho smoke và nhóm mã hóa cho acceptance. Đặt B offline, dùng C cho ca bị loại, rồi restart/reconnect theo case. |
| QA_SPAM | A và B có chat trực tiếp; B gửi tin có run ID, A report; Admin xác nhận đúng người/tin. Dùng C ngoài hội thoại và A tự report cho ca âm. Kiểm tra count trước/sau và tác động khóa lên socket đang mở. |
| QA_STATS | Dùng seed cố định và fixture bên dưới. Ghi timezone UTC+7, oracle SQL UI độc lập và thao tác phát sinh qua client thật. Với dữ liệu hoạt động, A mở app hai lần, gửi nhiều tin cho cùng B và cùng nhóm G, rồi đối chiếu 2 lượt mở, 1 người và 1 nhóm. |
| QA_LLM | Dùng provider thật, key từ nguồn cấu hình test và câu chat giả lập. Ghi request ID/status/usage được phép công bố. Dùng cấu hình test hợp lệ để kiểm rewrite/suggest và cấu hình test lỗi/timeout cho ca retry. Khi thiếu tài khoản/provider, ghi Blocked. |
| QA_RELEASE | Dùng bản zip/JAR thực tế cùng commit và SHA-256. Giải nén trên ba máy ghi rõ OS/JDK; dùng config riêng và test DB mới. Kiểm source, script, Git của ba người, ảnh/video/link, báo cáo và tự đánh giá theo mẫu chính thức. |

**Fixture bổ sung cho QA_STATS.** Trên DB test riêng, tạo A/B/C/D/E rồi tạo các
cạnh A–B, A–C, B–C, B–D, C–D. A có 2 bạn trực tiếp, 1 cấp hai, tổng 3; E
có 0. Để kiểm biên ngày 01/12/2026 giờ Việt Nam, dùng bốn tài khoản thử với
created_at UTC lần lượt `2026-11-30 16:59:59Z`, `2026-11-30 17:00:00Z`,
`2026-12-01 16:59:59Z`, `2026-12-01 17:00:00Z`. Chỉ hai mốc ở giữa thuộc
01/12. Lấy các username thử làm điều kiện truy vấn oracle để loại seed cũ.
Đối với A9, lặp hai lượt mở của cùng A trong cùng tháng và cộng một lượt B.
Oracle là 2 người distinct. Chọn năm không phát sinh hoạt động để kiểm 12 số 0.

## Bảng quyết định phân quyền

| Trạng thái | Request | Expected và side effect |
|---|---|---|
| Admin nhóm còn hiệu lực | Remove/promote thành viên hợp lệ | Thành công; đúng một thay đổi membership/quyền và đồng bộ client |
| Member thường hoặc người ngoài | Cùng packet remove/promote | Từ chối ở server; membership không đổi |
| Thành viên bị loại | Lấy envelope phiên bản mới, gửi/đọc tin mới | Từ chối; không trả khóa/nội dung mới và không ghi tin |
| Admin hệ thống có session hợp lệ | Endpoint Admin đúng quyền | Thành công; tác động DB đúng scope |
| User thường hoặc session hết hạn | Endpoint Admin | Từ chối; DB không đổi, không trả dữ liệu Admin |
| LOCKED/DELETED | Login hoặc gửi trên session cũ | Từ chối; không phát hành session/tin |
| Sender giả hoặc người ngoài | Gửi, đọc hoặc tìm hộ hội thoại | Identity theo session; từ chối hành vi trái quyền hoặc trường giả theo contract; không lộ/ghi sai dữ liệu |
| Bị block theo chiều cấm | Tìm/kết bạn/chat | Từ chối theo quy tắc của issue; không tạo request, tình bạn hoặc tin trái quyền |
| Người ngoài hội thoại | Report tin hoặc xóa hộ | Từ chối; không tạo report hay mốc xóa |
