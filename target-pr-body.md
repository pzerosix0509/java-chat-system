Refs #15

Triển khai chat riêng end-to-end trên PostgreSQL và socket đã xác thực. Mỗi cặp có một conversation; server lấy sender từ session, kiểm tra lại session/membership/account/block trong transaction, commit trước ACK và push. Retry cùng sender+clientMessageId trả lại cùng tin; nội dung khác với cùng key bị từ chối.

Thêm migration 005, CHAT_OPEN/LIST/SEND/HISTORY/SYNC, keyset time+id và giới hạn trang theo frame 64 KiB. Nối sidebar và nút Chat từ Tìm người/Bạn bè/Online; reconnect tải từ DB, gộp ACK/event/history đúng sender, bỏ callback cũ khi chuyển hội thoại.

Validation: 185 unit, 39 PostgreSQL/socket integration (12 CHAT-01), 3 JavaFX smoke đều đạt; 26 presenter regression đạt sau chỉnh trạng thái reconnect. JaCoCo mở rộng cho code mới, Failsafe được instrument; >=80% line / >=70% branch theo class. Handler/service 100%/100%, DAO 100%/93.5%. Không skip, không giảm gate. QA traceability và schema bundle check đạt.

Hướng dẫn migration, packet, test hai app, giới hạn và evidence: docs/chat-01.md. Migration giữ tin cũ, có thể replay; DB hiện có cần chạy 005 trước khi chạy server mới.

QA độc lập / review backend và UI: chưa chạy. Dùng Refs, không auto-close #15; chỉ đóng sau tích hợp và xác nhận tester/reviewer theo tiêu chí issue.
