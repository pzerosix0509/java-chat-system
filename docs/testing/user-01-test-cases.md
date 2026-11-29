# USER-01 (#12) — Test cases & hướng dẫn kiểm tra

Phạm vi: `UserApp`, điều hướng/shell, màn hình đăng ký/đăng nhập và session UI.
Liên quan U1/U5. Owner: @wrenevens. Review/tester chéo: @pzerosix0509.

## Trạng thái phụ thuộc

#8 đã xong (`origin/main`). #10 (protocol/chat client) và #11 (AUTH-01 server) **chưa merge** tại thời điểm tạo branch này. Vì vậy:

- Đã xong: UI, validation, state machine, session/listener, adapter socket có hợp đồng packet rõ, unit test.
- Chưa thể ký nghiệm thu tích hợp: đăng ký/đăng nhập với DB thật, logout invalidation phía server. Cần chạy lại checklist "Tích hợp" bên dưới sau khi #10/#11 vào `main`.

## Hợp đồng AUTH dùng trong adapter

Mỗi request là một dòng JSON (`\n`), server trả một dòng JSON cùng `requestId`:

```json
{"version":1,"type":"AUTH_LOGIN","requestId":"AUTH_LOGIN-<uuid>","payload":{"identifier":"hieu","password":"..."}}
```

```json
{"version":1,"type":"RESPONSE","requestId":"AUTH_LOGIN-<uuid>","ok":true,
 "result":{"sessionToken":"...","userId":9,"username":"hieu","fullName":"Hieu","role":"USER"}}
```

Lỗi: `{"version":1,"requestId":"...","ok":false,"error":{"code":"INVALID_CREDENTIALS","message":"..."}}`.
Các type: `AUTH_LOGIN`, `AUTH_REGISTER`, `AUTH_LOGOUT`. Host/port lấy từ `server.host`/`server.port`
qua `ConfigLoader`. Khi #10 merge `ChatClient` dùng chung, chỉ thay adapter
`ChatClientAuthGateway`, không đụng controller/presenter.

## Unit test (Surefire, `mvn -B verify`)

| ID | Case | Kết quả assert |
|---|---|---|
| TC-USER-AUTH-001 | Login thiếu identifier/password | `AuthValidation.validateLogin` trả lỗi; không gọi gateway |
| TC-USER-AUTH-002 | Login hợp lệ, server trả session | `UserSession` có token; state `SUCCEEDED`; payload đã trim |
| TC-USER-AUTH-003 | Sai mật khẩu (`INVALID_CREDENTIALS`) | state `FAILED`, message server, session vẫn rỗng |
| TC-USER-AUTH-004 | Double submit khi đang chờ | chỉ 1 request được gửi |
| TC-USER-AUTH-005  | UI executor bị trì hoãn (`Platform::runLater`) | state giữ `PROCESSING` đến khi executor chạy |
| TC-USER-AUTH-006 | Server trả role `ADMIN` cho app User | bị từ chối, session rỗng |
| TC-USER-AUTH-007 | Đăng ký confirm không khớp / password < 8 | không gọi gateway, error đúng |
| TC-USER-AUTH-008 | Đăng ký hợp lệ | field được trim, state `SUCCEEDED` |
| TC-USER-AUTH-009 | Gateway ném exception đồng bộ | state `FAILED`, message không rỗng |
| TC-USER-SESSION-001 | set/clear/removeListener | listener nhận đúng snapshot; listener đã gỡ không nhận event |
| TC-USER-PACKET-001 | Response ok/error/sai requestId/sai version/malformed/thiếu token | parse đúng hoặc `AuthFailure` có code tương ứng |
| TC-USER-PACKET-002 | Gateway đã `close()` | future fail ngay, không mở socket |

UI integration (`-Pui-smoke`, Xvfb/Display thật):

| ID | Case | Kết quả assert |
|---|---|---|
| TC-USER-FXML-001 | `UserApp.start()` load login.fxml | root/scene không null, stage hiển thị |
| TC-USER-FXML-002 | `main_layout.fxml` + 5 route (chat/bạn bè/nhóm/hồ sơ/mật khẩu) | mọi FXML load được bằng `UserNavigator`, controller không null |

Chạy: `JAVA_HOME=<JDK21> ./mvnw -B -ntp clean verify`;
thêm `-Pui-smoke` để chạy cả Failsafe UI ở trên.

## Kiểm tra tay (sau khi #10/#11 merge)

1. Chạy server thật theo README với DB sạch có seed tài khoản ACTIVE.
2. `./mvnw -Puser-ui javafx:run` → màn hình login load (FXML thật, không lỗi controller).
3. Đăng ký tài khoản mới → alert/xử lý thành công → quay lại login → đăng nhập thành công → shell hiện.
4. Trên shell bấm lần lượt Tin nhắn / Bạn bè / Nhóm / Hồ sơ / Mật khẩu: nội dung đổi, không lỗi FXML.
5. Đăng xuất → về login; kiểm tra từ DB/log rằng session đã bị vô hiệu hóa.
6. Tắt server rồi bấm Login: hiện "Không thể kết nối đến server...", UI không treo/không đóng.
7. Nhập sai mật khẩu: hiện message từ server, UI vẫn dùng được; thử lại được ngay.
8. Nhập field sai validation: không có request nào tới server.

## Evidence cần gắn khi bàn giao

- Commit/build ID, JDK 21 patch version, OS, lệnh verify và log JUnit/JaCoCo.
- Ảnh màn hình login/register/shell/logout (đã che secret) trên DB thật.
- Kết quả tester chéo #41 ghi rõ Pass/Fail/Blocked; Không tự ký QA passed.
