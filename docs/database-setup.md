# Chạy PostgreSQL cho thành viên trong nhóm

Chạy các lệnh PowerShell bên dưới tại **thư mục gốc repo có `pom.xml`**.
Mỗi thành viên có DB local riêng. Nhóm dùng **PostgreSQL 17**, cùng phiên bản
với CI; không dùng MySQL. JDK 21 cần cho bước kiểm tra từ Java.

Chọn **một** cách: A dùng Docker Desktop, B dùng PostgreSQL đã cài trực tiếp.
Các tên/mật khẩu ví dụ chỉ dành cho môi trường local. Không commit mật khẩu
thật; server giữ thông tin DB, client Admin/User chỉ cần endpoint của server.

## A. Máy có Docker Desktop

### 1. Tạo và chạy DB lần đầu

Mở Docker Desktop, chờ engine sẵn sàng, kiểm tra:

```powershell
docker version
```

Tạo container và volume lưu dữ liệu (lệnh `docker run` chỉ chạy lần đầu):

```powershell
$env:CHATAPP_DB_PASSWORD = 'chatapp-local-only'
docker run --name chatapp-postgres --detach --publish 127.0.0.1:5432:5432 --env POSTGRES_USER=chat_app --env POSTGRES_PASSWORD=$env:CHATAPP_DB_PASSWORD --env POSTGRES_DB=chat_app_db --volume chatapp_pg17_data:/var/lib/postgresql/data postgres:17
docker exec chatapp-postgres pg_isready -U chat_app -d chat_app_db
```

Chỉ tiếp tục khi thấy `accepting connections`; nếu DB đang khởi tạo, chờ vài
giây rồi chạy lại `pg_isready`. Thông tin kết nối:

| Trường | Giá trị ví dụ |
|---|---|
| Host / port từ máy host | `127.0.0.1:5432` |
| Database | `chat_app_db` |
| Username | `chat_app` |
| Password | Giá trị đã đặt trong `CHATAPP_DB_PASSWORD` |
| JDBC URL | `jdbc:postgresql://127.0.0.1:5432/chat_app_db` |

Nếu port 5432 đã có PostgreSQL khác, dùng `127.0.0.1:5433:5432` khi tạo
container và đổi port trong JDBC/IDE/test URL sang 5433. Các lệnh `docker exec`
vẫn kết nối trong container, không cần đổi port.

### 2. Import schema và kiểm tra bảng

Không cần cài `psql` trên máy host; dùng `psql` trong container:

```powershell
docker cp .\database\sql chatapp-postgres:/tmp/
docker exec --workdir /tmp/sql chatapp-postgres psql -X -v ON_ERROR_STOP=1 -U chat_app -d chat_app_db -f chat_app_schema.sql
docker exec chatapp-postgres psql -X -U chat_app -d chat_app_db -c '\dt public.*'
docker exec chatapp-postgres psql -X -U chat_app -d chat_app_db -c 'SELECT role_code FROM roles ORDER BY role_code;'
```

DB mới hiện có **19 bảng ứng dụng**, role `ADMIN` và `USER`.
Schema chưa seed tài khoản đăng nhập hoặc dữ liệu chat demo. User/nhóm/tin nhắn
do luồng ứng dụng hoặc seed của DATA-01 (#9) bổ sung; đừng mặc định có sẵn
tài khoản `admin` chỉ vì bảng `roles` có `ADMIN`.

`ON_ERROR_STOP=1` giúp import dừng ngay khi SQL lỗi; phải sửa lỗi rồi mới tiếp tục.
Entrypoint có lệnh `\i schema/...`, nên working directory `/tmp/sql` là bắt buộc
với lệnh trên. Copy lại SQL trước khi import nếu vừa pull thay đổi schema.

### 3. Dùng lại vào ngày hôm sau

```powershell
docker stop chatapp-postgres
# Lần làm việc sau: mở Docker Desktop rồi chạy
docker start chatapp-postgres
docker exec chatapp-postgres pg_isready -U chat_app -d chat_app_db
```

Volume giữ dữ liệu sau stop/start. Không chạy lại `docker run` với cùng tên.
`POSTGRES_USER/PASSWORD/DB` chỉ khởi tạo khi volume rỗng; đổi biến môi trường
hoặc đổi file cấu hình Java không tự đổi mật khẩu trong DB đã có dữ liệu.

## B. Máy đã cài PostgreSQL trực tiếp

Khởi động PostgreSQL service. Kiểm tra `psql --version`; nếu PowerShell không
nhận lệnh, thêm thư mục `bin` của PostgreSQL vào PATH hoặc dùng đường dẫn đầy đủ.

Ví dụ dùng user local `postgres` (nhập mật khẩu đã chọn lúc cài):

```powershell
psql -X -h 127.0.0.1 -p 5432 -U postgres -d postgres -c 'CREATE DATABASE chat_app_db;'
Push-Location .\database\sql
psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 5432 -U postgres -d chat_app_db -f chat_app_schema.sql
Pop-Location
psql -X -h 127.0.0.1 -p 5432 -U postgres -d chat_app_db -c '\dt public.*'
```

Nếu `chat_app_db` đã tồn tại, bỏ qua `CREATE DATABASE`; kiểm tra đúng DB rồi mới
import/migrate. Schema có `pgcrypto`, nên lần import đầu cần tài khoản có quyền
tạo extension. Ví dụ `postgres` chỉ dùng cho phát triển local.

Trong bước cấu hình Java bên dưới, dùng `db.username=postgres` và mật khẩu
của bản PostgreSQL cài trực tiếp thay cho giá trị Docker.

IntelliJ/pgAdmin có thể kết nối bằng cùng host/port/database/user. Entrypoint
`chat_app_schema.sql` dùng meta-command của **psql**, không chạy nguyên file đó
trong JDBC console. Nếu dùng console SQL, chạy nội dung từng file
`schema/00_database.sql` đến `schema/60_views.sql` theo thứ tự trên đúng DB.

## C. Kiểm tra Java kết nối được DB

Tại thư mục gốc repo, copy file nếu chưa có; giữ file local đang dùng nếu đã có:

```powershell
if (-not (Test-Path release/server.local.properties)) {
    Copy-Item release/server.example.properties release/server.local.properties
}
```

Sửa các dòng tương ứng trong `release/server.local.properties`:

```properties
db.url=jdbc:postgresql://127.0.0.1:5432/chat_app_db
db.username=chat_app
db.password=
```

Với cách B, đổi username thành user PostgreSQL của bạn. Trong **cùng terminal**:

```powershell
$env:CHATAPP_DB_PASSWORD = 'chatapp-local-only'
.\mvnw.cmd -Pconfig-check '-Dapp.config=release/server.local.properties' '-Dexec.args=--connect-db' compile exec:java
```

Thay mật khẩu mẫu bằng mật khẩu DB thực tế của bạn. Kết quả mong đợi:

```text
Configuration OK: server=localhost:8888
PostgreSQL connection OK: SELECT 1
```

`SELECT 1` chỉ xác nhận kết nối, **không xác nhận schema đã import**; cần cả
bước liệt kê bảng ở trên. Biến môi trường ưu tiên hơn file cấu hình; terminal
mới phải đặt lại mật khẩu. File `*.local.properties` đã được Git ignore.
Nếu đang đặt `CHATAPP_DB_URL`/`CHATAPP_DB_USERNAME`, kiểm tra giá trị vì chúng
cũng có thể ghi đè file local.

Ở trạng thái CORE-01, profile `server` mới kiểm tra cấu hình rồi kết thúc;
TCP accept loop thuộc #10. DB kết nối thành công chưa đồng nghĩa toàn bộ chat
backend đã hoàn thiện. Không dùng `DatabaseSmokeTest` hard-code thông tin cũ
thay cho `config-check` này.

macOS/Linux dùng `./mvnw` và cú pháp export biến môi trường của shell tương ứng.

## D. DB riêng cho integration test

DB test phải tên **`core01_test`**, tách khỏi `chat_app_db`. Với container cách A:

```powershell
docker exec chatapp-postgres psql -X -v ON_ERROR_STOP=1 -U chat_app -d postgres -c 'CREATE DATABASE core01_test;'
$env:CHATAPP_TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:5432/core01_test'
$env:CHATAPP_TEST_DB_USERNAME = 'chat_app'
$env:CHATAPP_TEST_DB_PASSWORD = $env:CHATAPP_DB_PASSWORD
.\mvnw.cmd -B -ntp clean verify
```

Chỉ tạo DB test một lần. Với PostgreSQL cài trực tiếp, dùng `psql` tạo DB như
cách B và đổi username/password trong ba biến test. Nếu đổi port, sửa test URL.
CORE-01 IT tự tạo bảng tạm trong transaction và rollback; chưa cần import toàn
bộ schema chat vào DB test. Các feature IT về sau phải tự quản fixture/schema.

Có `CHATAPP_TEST_DB_URL` thì profile `postgres-it` tự kích hoạt. Kiểm tra report
trong `target/failsafe-reports/` có test chạy, không fail/error/skip; unit report
ở `target/surefire-reports/`, coverage ở `target/site/jacoco/index.html`.
Không có biến test thì `verify` không chạy PostgreSQL IT. Tuyệt đối không đặt
test URL trỏ tới DB demo; test hiện kiểm tra tên DB để tránh nhầm.

## E. Khi pull SQL mới và xử lý lỗi

- **DB mới:** import `chat_app_schema.sql`; không chạy migration LLM sau đó.
- **DB cũ thiếu cột LLM context:** sau khi kiểm tra schema/backup local, chạy
  `migrations/001_add_llm_usage_context.sql` đúng một lần trên DB cũ. Migration
  không idempotent; nếu báo cột đã tồn tại, dừng kiểm tra, không drop bảng.
- DDL có `IF NOT EXISTS` giúp bỏ qua bảng đã có, **không tự nâng cấp cấu trúc bảng
  cũ**. Thay đổi cấu trúc cần migration do owner DB cung cấp. Không xóa DB/volume
  để sửa lỗi nếu cần giữ dữ liệu.

| Triệu chứng | Kiểm tra / cách xử lý |
|---|---|
| Không nhận `docker` / `psql` | Cài công cụ tương ứng, mở terminal mới, kiểm tra PATH; Docker cần engine đang chạy. |
| Container name đã tồn tại | Dùng `docker start chatapp-postgres`; xem `docker ps -a`. |
| Port 5432 bị chiếm | Dùng service có sẵn hoặc host port 5433 và cập nhật các URL. |
| SQLSTATE `08001` / connection refused | Kiểm tra engine/service, `pg_isready`, host và port. |
| SQLSTATE `28P01` | Sai username/password; kiểm tra cả biến môi trường và mật khẩu thật của volume cũ. |
| SQLSTATE `3D000` | Database chưa tạo hoặc URL sai tên. |
| `relation ... does not exist` | Sai DB/schema hoặc chưa import; xem kết quả `\dt public.*`. |
| `schema/....sql: No such file` | Sai working directory khi dùng entrypoint có `\i`. |
| IT yêu cầu `core01_test` | Dùng DB test riêng, không dùng URL `chat_app_db`. |

**Checklist sẵn sàng cho teammate:** DB chạy → import không lỗi → thấy bảng/role
→ Java `SELECT 1` thành công → IT chạy trên DB test riêng. Các file
`script/01...06` hiện còn placeholder; nguồn schema chạy được nằm trong
`database/sql/`, việc hoàn thiện bộ SQL nộp theo #9.
