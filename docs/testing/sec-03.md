# SEC-03 — Rà quyền server và bằng chứng tự kiểm tra

Issue: https://github.com/pzerosix0509/java-chat-system/issues/31
Base: `e5bd870` (origin/main), nhánh `codex/sec-03`.
Ngày thực hiện: 09/12/2026, UTC+7.

## Phạm vi và trách nhiệm

Phú điều phối common/server, chat, key và transport. Hiếu giữ ownership nghiệp
vụ social/group/report/LLM; Văn giữ Auth/Admin/DB. Patch trong nhánh này được
chuẩn bị theo yêu cầu của Phú; không đại diện cho xác nhận của Hiếu/Văn.
Văn kiểm thử độc lập phần Phú; Phú kiểm phần Hiếu; Hiếu kiểm phần Văn. Chưa gắn
qa:passed và chưa đóng #31. PR phải review rồi mới tích hợp; QA chéo chạy lại
trên commit tích hợp. Các sửa đổi không đổi schema hoặc JSON protocol version.

## Bảng quyền đã rà từ ServerMain

| Nhóm request | Identity và kiểm tra server | Điểm thực thi / bằng chứng |
|---|---|---|
| AUTH_REGISTER/LOGIN | Public; role từ DB, trạng thái ACTIVE; đăng ký chỉ USER; password capacity bound | AccountAuthService, AccountRepository; AccountAuthIT |
| AUTH_RESUME/LOGOUT | Bearer token được xác minh từ DB; logout chỉ thu hồi token được cung cấp | AccountAuthService; AccountAuthIT |
| AUTH_RESET_REQUEST/CONFIRM | Public theo thiết kế; OTP/expiry/attempt/rate limit; không lấy actor từ client | PasswordResetHandler/Repository; AccountAuthIT, ResetRateLimiterTest |
| AUTH_PASSWORD_CHANGE / AUTH_PROFILE_* | Actor từ socket session; password hiện tại/role; cập nhật profile của actor | AccountAuthService/UserProfileHandler; AccountAuthIT, SecurityAuditIT |
| USER_SEARCH / SEARCH_USERS | Actor từ session; chỉ projection công khai; lọc block cả hai chiều | SearchHandler/FriendDao; SecurityAuditIT |
| FRIEND_PROFILE_GET | Session actor + active pair + friendship + block dưới khóa DB | UserProfileHandler/FriendshipService; FriendshipIT |
| FRIEND_REQUEST/REQUESTS_LIST/ACCEPT/REJECT/REMOVE | Actor từ session; accept/reject đúng receiver; active pair, pending và block trong transaction | FriendshipHandler/Service; FriendshipIT |
| BLOCK_ADD/REMOVE/LIST | Actor từ session; block do chính actor sở hữu; xóa friendship và hủy lời mời cùng transaction | BlockHandler/Service/Dao; FriendshipIT |
| FRIENDS_LIST/PRESENCE_LIST/HEARTBEAT | Session authorize; danh sách bạn thuộc actor và quy tắc visibility | AccountAuthService/ServerSessionManager; AccountAuthIT |
| CHAT_OPEN/LIST/SEND/HISTORY/SYNC/HIDE/CLEAR/SEARCH | Actor từ session; recheck session trong transaction; membership/ownership/block; history/search lọc hide/clear | DirectMessageHandler/ChatService/MessageDao; DirectMessageIT |
| GROUP_CREATE/LIST/MEMBERS/RENAME/ADD_MEMBER/PROMOTE_MEMBER/REMOVE_MEMBER/LEAVE | Actor từ session; USER session; group lock rồi recheck session trong cùng transaction; member/admin từ DB | GroupHandler/Service/Dao; GroupChatIT, SecurityAuditIT |
| KEY_REGISTER/GET_PUBLIC/STATE/GET/STAGE/ALLOCATE_PREFIX/BACKUP_GET/BACKUP_PUT, GROUP_KEY_COMMIT | Session + USER + membership; envelope theo actor; stage/commit admin, version và roster; backup theo actor | GroupKeyHandler/Service; GroupCryptoIT |
| REPORT_CREATE | Reporter từ session; target hợp lệ; tin phải còn được reporter truy cập, không hidden/cleared, có envelope nếu mã hóa | SpamReportHandler/Dao; SecurityAuditIT, DirectMessageIT |
| Tất cả ADMIN_* đang đăng ký | Router kiểm login_role ADMIN và role DB; status/session được kiểm trước dispatch; target/action/bộ lọc tại service | AdminUsers/AdminSpamReports/GroupAdminDao/StatisticsDao; SecurityAuditIT, AccountAuthIT, FriendshipIT, GroupChatIT |
| LLM_REWRITE (mode REWRITE/SUGGEST_REPLY) | Actor từ session và role USER; API chỉ nhận text, không tải history theo conversationId từ payload | LlmHandler/Service/Client; SecurityAuditIT, LlmSecurityTest |
| PING/ECHO | Public tiện ích protocol, không đọc DB | ProtocolTest, PingIT |

`USER_GET` là enum dự trữ, chưa có handler: server trả UNKNOWN_TYPE.
`GroupMessageHandler` dùng pipeline CHAT_* chung. `AuthHandlers` legacy không
được ServerMain đăng ký. Handler nghiệp vụ đăng ký bằng `register` luôn từ chối
nếu chưa gắn session manager. Các fake endpoint UI phải khai báo public trong
src/test bằng PublicTestHandlers; không có bypass này trong src/main.

## Phát hiện và sửa

| ID | Trước sửa | Sau sửa | Owner nghiệp vụ / tester |
|---|---|---|---|
| SEC31-B01 | Router thiếu session manager vẫn chạy protected handler | INVALID_SESSION trước gọi handler | Phú / Văn |
| SEC31-B02 | Thành viên đã bị loại vẫn report được tin nhóm gửi sau khi bị loại | Từ chối, không tạo report; áp dụng visibility hide/clear/envelope | Hiếu / Phú |
| SEC31-B03 | GROUP_RENAME đang chờ group lock vẫn ghi sau khi session bị thu hồi | Group lock rồi xác minh session trong transaction; rollback/không thay đổi | Hiếu, Phú phối hợp session / Văn |
| SEC31-B04 | LLM log exception.toString và lưu message chỉ lọc Bearer; parser có thể chứa dữ liệu provider | Log/lưu loại exception; lỗi trả client dùng thông báo cố định, kể cả cấu hình API key không hợp lệ; parser không kèm cause chứa body | Hiếu / Phú |
| SEC31-B05 | TCP có thể kết nối/bind LAN mà không bảo vệ credential/session | TLS xác thực hostname/CA; plaintext chỉ loopback; không fallback | Phú / Văn |

B01/B02/B03 có regression chạy Fail trên code trước sửa. B04 có test response
provider JSON lỗi chứa marker bí mật; B05 có các phiên TLS thật và ca từ chối.
Bug đã tạo theo owner, còn mở chờ retest độc lập:
[B01 #73](https://github.com/pzerosix0509/java-chat-system/issues/73),
[B02 #74](https://github.com/pzerosix0509/java-chat-system/issues/74),
[B03 #75](https://github.com/pzerosix0509/java-chat-system/issues/75),
[B04 #76](https://github.com/pzerosix0509/java-chat-system/issues/76),
[B05 #77](https://github.com/pzerosix0509/java-chat-system/issues/77).

## Bảng test âm / expected và actual

Cột actual là kết quả tự kiểm tra của developer khi bộ verify đã đạt; không phải
ký QA độc lập. Mỗi method dưới đây có assertion cho response và/hoặc DB.

| TC | Kịch bản / expected | Test thực thi | Actual |
|---|---|---|---|
| SEC31-01 | Thiếu session manager: protected handler không chạy | ProtocolTest.protectedHandlersFailClosedWithoutSessionManager | Pass — khớp expected |
| SEC31-02 | Anonymous bị chặn trước payload tại các domain đã đăng ký | SecurityAuditIT.anonymousCannotEnterAnyRegisteredDomain | Pass — khớp expected |
| SEC31-03 | USER/anonymous không gọi được mọi ADMIN_* trong enum đang hỗ trợ | SecurityAuditIT.everyAdminRequestRejectsUserAndAnonymousBeforeReadingPayload | Pass — khớp expected |
| SEC31-04 | Không đăng ký ADMIN hoặc login sai role/status | AccountAuthIT.registrationValidatesUntrustedSocketPayload, loginRequiresDatabaseRoleAndActiveStatusForBothClients | Pass — khớp expected |
| SEC31-05 | Logout/expire/replace session mất quyền | AccountAuthIT.registerLoginLogoutAndAuditOverTcp, secondDeviceReplacesFirstAndLockRevokesTheOpenSocket | Pass — khớp expected |
| SEC31-06 | LOCKED/DELETED mất quyền trên socket cũ và resume | SecurityAuditIT.inactiveAccountCannotUseAlreadyOpenSocket (2 biến thể) | Pass — khớp expected |
| SEC31-07 | Profile/sender/reporter không giả danh bằng payload | SecurityAuditIT.reporterAndProfileIdentityComeFromSession; AccountAuthIT.profileRejectsDuplicateUsesSessionIdentityAndSurvivesServerRestart | Pass — khớp expected |
| SEC31-08 | Ngoài hội thoại không đọc/gửi/history/sync | DirectMessageIT.outsidersLeftMembersBlocksAndInactiveUsersCannotReadOrSend | Pass — khớp expected |
| SEC31-09 | Search/hide/clear chỉ phạm vi actor, keyword SQL là dữ liệu | DirectMessageIT.literalSearchPaginationAndMembershipAreEnforced, hiddenAndClearedHistoryRemainPrivateAfterNewLogin | Pass — khớp expected |
| SEC31-10 | Block hai chiều chặn search/friend/chat | SecurityAuditIT.blockedSearchAndSqlInputsNeverExposeBlockedAccount; FriendshipIT.blockRollbackRestoresExistingRowsThenBlockPreventsRequestsAndChat | Pass — khớp expected |
| SEC31-11 | Người ngoài không accept/reject lời mời hộ | FriendshipIT.rejectAcceptRemoveAndRefreshOnlyTheInvolvedClients | Pass — khớp expected |
| SEC31-12 | Member/người ngoài không promote/remove/lấy member/key/history | SecurityAuditIT.memberAndOutsiderCannotPromoteRemoveOrReadGroupKeys | Pass — khớp expected |
| SEC31-13 | Envelope và backup theo actor, không nhận userId giả | GroupCryptoIT.keyPermissionsMissingIdentityAndNonceOwnershipFailClosed, identityBackupIsOpaqueCasAndCannotReplaceRegisteredIdentity | Pass — khớp expected |
| SEC31-14 | Người bị loại không lấy khóa/tin mới; rotation/rejoin theo contract | GroupCryptoIT.realCryptoRotationOfflineRejoinRestartAndPromotion | Pass — khớp expected |
| SEC31-15 | Report không sử dụng tin sau khi rời nhóm/đã hidden/cleared | SecurityAuditIT.formerMemberCannotReportNewGroupMessages, hiddenAndClearedMessagesCannotBeUsedAsReportEvidence | Pass — khớp expected |
| SEC31-16 | Session bị thu hồi trong lúc chờ khóa không đổi nhóm | SecurityAuditIT.groupMutationRechecksSessionAfterWaitingForGroupLock | Pass — khớp expected |
| SEC31-17 | Accept/block lỗi rollback; concurrent accept/block nhất quán | FriendshipIT.failedAcceptRestoresPendingAndSuccessfulRetryCreatesFriendship, concurrentCrossRequestsAcceptsAndBlockPreserveOneRelationship | Pass — khớp expected |
| SEC31-18 | Remove lỗi không thay membership/revision; retry thành công | SecurityAuditIT.membershipAndRotationFlagRollBackTogetherOnDatabaseFailure | Pass — khớp expected |
| SEC31-19 | Rotation lỗi commit rollback envelope/version/staging; stale roster bị từ chối | GroupCryptoIT.incompleteStagingStaleRosterAndConcurrentAdminsAreAtomic (deferred trigger + retry) | Pass — khớp expected |
| SEC31-20 | Admin review report atomic; USER không review/lock hộ | DirectMessageIT.adminReviewsRealSpamReportsAndRevokesTargetSession | Pass — khớp expected |
| SEC31-21 | SQL values bind; sort chỉ allowlist | AdminRulesTest, AdminSpamReportsTest, GroupAdminDaoTest, StatisticsDaoTest; SecurityAuditIT.blockedSearchAndSqlInputsNeverExposeBlockedAccount | Pass — khớp expected |
| SEC31-22 | Packet malformed/duplicate key/version/size không lọt handler | ProtocolTest, PingIT | Pass — khớp expected |
| SEC31-23 | LLM error không lộ marker dữ liệu/provider secret | LlmSecurityTest; SecurityAuditIT.llmFailuresStoreOnlyMetadataAndNeverLogProviderContent | Pass — khớp expected |
| SEC31-24 | TLS đúng CA/host trao đổi packet; sai CA/host/timeout không fallback | TransportTest | Pass — khớp expected |
| SEC31-25 | Plaintext không bind wildcard/kết nối ngoài loopback | TransportTest.plaintextCannotBindOrConnectBeyondLoopback | Pass — khớp expected |

Các đường SQL thực thi từ input dùng PreparedStatement; các đoạn nối ORDER BY
được rà qua allowlist tại AdminRules/AdminSpamReports/GroupAdminDao/StatisticsDao.
Không coi việc tìm thấy prepareStatement là bằng chứng đủ: đã đối chiếu chỗ nối
chuỗi và chạy input chứa dấu nháy/biểu thức SQL. Các log trong server hiện dùng
SQLSTATE, mã lỗi hoặc loại exception; không log raw packet/password/hash/key.

## Kết quả tự kiểm tra

- `clean verify` đạt sau các sửa chính; `verify` cuối sau hardening lỗi LLM:
  **270 unit + 79 integration, 0 failure/error/skip**, kết thúc 09/12/2026
  16:49:23 UTC+7. SecurityAuditIT có 16 ca, thêm TLS/LLM và regression hiện có.
- Coverage gate 80% line / 70% branch cho từng class trong include đạt; đã thêm
  các lớp transport, network, group, report và LLM sửa trong #31 vào gate.
- QA traceability validator đạt: 74 requirements, 32 issues, 64 baseline cases.
- [Kết quả máy đọc và SHA-256 source đã kiểm thử](sec-03-results.json).
- JUnit/coverage local nằm trong target; CI và reviewer/QA độc lập còn chờ.

## Môi trường local và giới hạn evidence

Local: Windows, Temurin JDK 21.0.12.1+1; PostgreSQL 17.12 cluster riêng trên loopback:55431,
role test riêng với scram-sha-256; core01_test và database seed data01_*_fresh.
Không sửa database ứng dụng đang chạy trên cổng 5432.
Máy này không có psql; seed local được nạp bằng JDBC từ đúng các script
02_create_tables, 03_add_constraints, 04_sample_data, 05_views_and_reports
(chỉ bỏ meta-command psql set/encoding). SeedDataIT xác minh hash/role/envelope
thật. Runner migration/seed đầy đủ và UI smoke sẽ được kiểm chứng trong CI.

## Cách tái chạy

Dùng JDK 21, Maven Wrapper, PostgreSQL 17 biệt lập; không dùng DB demo/chung.

```powershell
# Chuẩn bị fixture đúng theo CI/QA-00 (cần psql).
$env:PGHOST='127.0.0.1'
$env:PGPORT='<port-test>'
$env:PGUSER='<test-role>'
$env:PGPASSWORD='<test-password>'
python .github/scripts/verify_database.py --keep-databases --output <evidence-folder>
# Tạo core01_test trong cluster biệt lập; lấy fresh_database từ summary.json.
$env:CHATAPP_TEST_DB_URL='jdbc:postgresql://127.0.0.1:<port-test>/core01_test'
$env:CHATAPP_TEST_DB_USERNAME='<test-role>'
$env:CHATAPP_TEST_DB_PASSWORD='<test-password>'
$env:CHATAPP_DATA01_DB_URL='jdbc:postgresql://127.0.0.1:<port-test>/<fresh_database>'
.\mvnw.cmd -B -ntp clean verify
```

Bằng chứng JUnit/coverage ở target/surefire-reports, target/failsafe-reports,
target/site/jacoco. CI có thêm migration/seed runner và UI smoke Linux/Xvfb.
Ca cố tình gây lỗi SQL sẽ có log ERROR SQLSTATE 23514; kết quả JUnit mới là oracle.
Hướng dẫn triển khai TLS: [sec-03-transport.md](../security/sec-03-transport.md).

## Điều kiện còn cần trước đóng issue

- CI trên commit PR đạt và reviewer kiểm phạm vi bị ảnh hưởng.
- Văn/Hiếu kiểm thử chéo trên code tích hợp, ghi build + evidence, xác nhận thật.
- Kiểm tra User/Admin/server trên máy triển khai với chứng chỉ thật.
- Không còn S1/S2; bug đã sửa vẫn chờ tester retest, không tự đóng bằng merge.
