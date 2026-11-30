# CORE-02 · Giao tiếp TCP giữa client và server

Mỗi kết nối giữ một bộ đọc và phục vụ nhiều request theo thứ tự server nhận được. Client có thể gửi nhiều request đang chờ và ghép response theo ID. Hai handler chẩn đoán có sẵn là PING và ECHO. Server đọc cấu hình ngoài ở ServerMain; hai handler này chạy độc lập với PostgreSQL.

## Packet v1

Mỗi dòng là một JSON object UTF-8, kết thúc bằng LF. Giới hạn 65.536 byte trước LF (tính cả CR nếu dùng CRLF). Xuống dòng trong chuỗi phải được JSON escape. Version là số nguyên 1. Mỗi request dùng một requestId mới, từ 1 đến 128 ký tự và một payload kiểu object.

```jsonl
{"version":1,"type":"PING","requestId":"r1","payload":{}}
{"version":1,"type":"RESPONSE","requestId":"r1","ok":true,"result":{"type":"PONG"}}
{"version":1,"type":"ECHO","requestId":"r2","payload":{"text":"Chào 👋\nDòng hai","n":17}}
{"version":1,"type":"RESPONSE","requestId":"r2","ok":true,"result":{"text":"Chào 👋\nDòng hai","n":17}}
{"version":1,"type":"RESPONSE","requestId":"r3","ok":false,"error":{"code":"UNKNOWN_TYPE","message":"Unsupported request type"}}
{"version":1,"type":"EVENT","event":"CHAT_MESSAGE","payload":{"messageId":17}}
```

Event do server gửi độc lập trên cùng socket. VERSION, BAD_REQUEST và UNKNOWN_TYPE cho phép gửi request tiếp theo. MALFORMED hoặc OVERSIZE khi đọc frame khiến server gửi lỗi với requestId null rồi đóng kết nối đó. Handler có thể trả mã lỗi nghiệp vụ qua Protocol.Failure. Lỗi runtime ngoài dự kiến trả INTERNAL và giữ thông tin nội bộ tại server.

## Thêm handler

Tạo MessageRouter khi khởi động và đăng ký handler trước khi gọi ChatServer.serve. Handler nhận payload và kênh gửi event của client hiện tại. Ví dụ ghép một service đã có:

```java
router.register(DomainRequest.USER_GET.name(), (payload, events) -> {
    var query = mapper.treeToValue(payload, DomainRequest.UserId.class);
    return mapper.valueToTree(userService.getPublicProfile(query.userId()));
});
```

Owner xử lý validation, xác thực và quyền ở server trước khi gọi service/DAO. Chuyển lỗi dữ liệu đầu vào sang Protocol.Failure("BAD_REQUEST", ...) để trả lỗi đúng ID. Với sự kiện, gọi events.send("CHAT_MESSAGE", payload) trên kết nối của người nhận đã được xác thực. Việc gắn tài khoản với kết nối, xử lý logout và reconnect thuộc CORE-03.

DomainRequest là danh mục type và lớp DTO Java cho AUTH, USER, FRIEND/BLOCK, CHAT, GROUP/KEY, REPORT, ADMIN và LLM. Tên có dạng DOMAIN_ACTION. Các DTO hiện tại quy định payload đầu tiên cho từng nhóm; bổ sung DTO khi tích hợp nghiệp vụ. Type chỉ chạy sau khi owner đăng ký handler. Dữ liệu công khai, enum và kiểu ngày giờ theo [hợp đồng DATA-01](data-01-contract.md). CHAT_HISTORY dùng beforeMessageId làm con trỏ và limit làm kích thước trang.

## Tích hợp JavaFX

Mở ChatClient(host, port, connectTimeout) trong JavaFX Task/Service hoặc worker thread. request(type, payload, timeout) trả CompletableFuture chứa response đầy đủ. Đọc result khi thành công. Khi thất bại, kiểm tra Protocol.Failure.code(), TimeoutException hoặc IOException. Timeout chỉ hết thời gian chờ cục bộ; server có thể đã xử lý request. Khi ghi dữ liệu, chỉ retry nếu nghiệp vụ hỗ trợ chống trùng.

onEvent(listener) trả về subscription để hủy đăng ký. Listener chạy trên worker theo thứ tự event nhận được. Dùng Platform.runLater khi cập nhật control JavaFX. Đóng ChatClient khi kết thúc phiên; các request còn chờ nhận lỗi. Server đóng listener và client socket khi shutdown.

## Kiểm tra

Chạy hai terminal theo README để thấy PONG và ECHO. Từ thư mục gốc trên Windows, chạy unit suite, coverage gate và hai integration test TCP:

```powershell
.\mvnw.cmd -B -ntp clean verify failsafe:integration-test failsafe:verify '-Dit.test=PingIT'
```

ProtocolTest kiểm tra khung rời/gộp, giới hạn byte và mã lỗi router. PingIT dùng loopback với cổng do hệ điều hành cấp để kiểm tra Unicode ECHO, hai request đồng thời, response đảo thứ tự, timeout, event, disconnect và cách ly client gửi JSON hỏng. Báo cáo nằm trong target/surefire-reports, target/failsafe-reports và target/site/jacoco. Tester dùng TC-QACORE02-001 đến 003 trong Test Plan #41 để ghi nhận kết quả độc lập.
