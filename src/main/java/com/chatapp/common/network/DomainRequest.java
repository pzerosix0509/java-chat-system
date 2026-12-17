package com.chatapp.common.network;

import java.util.List;

/** Reserved v1 request types and wire payloads. Services register handlers separately. */
public enum DomainRequest {
    AUTH_LOGIN(Login.class), AUTH_REGISTER(Register.class), AUTH_LOGOUT(Logout.class), AUTH_PROFILE_GET(ProfileGet.class), AUTH_PROFILE_UPDATE(ProfileUpdateRequest.class), FRIEND_PROFILE_GET(ProfileFriendGet.class),
    USER_GET(UserId.class), USER_SEARCH(SearchUsers.class), FRIEND_REQUEST(UserId.class),
    FRIEND_REQUESTS_LIST(ProfileGet.class), FRIEND_ACCEPT(FriendRequestId.class),
    FRIEND_REJECT(FriendRequestId.class), FRIEND_REMOVE(UserId.class),
    BLOCK_ADD(UserId.class), BLOCK_REMOVE(UserId.class), BLOCK_LIST(ProfileGet.class),
    AUTH_PASSWORD_CHANGE(PasswordChange.class),
    AUTH_RESET_REQUEST(ResetRequest.class), AUTH_RESET_CONFIRM(ResetConfirm.class),
    CHAT_HIDE(Hide.class), CHAT_CLEAR(GroupId.class), CHAT_SEARCH(MessageSearch.class),
    CHAT_OPEN(UserId.class), CHAT_LIST(ConversationList.class), CHAT_SEND(Send.class), CHAT_HISTORY(History.class), CHAT_SYNC(Sync.class),
    GROUP_CREATE(GroupCreate.class), GROUP_LIST(ProfileGet.class), GROUP_RENAME(GroupRename.class),
    GROUP_ADD_MEMBER(GroupMember.class), GROUP_PROMOTE_MEMBER(GroupMember.class),
    GROUP_REMOVE_MEMBER(GroupMember.class), GROUP_LEAVE(GroupId.class), GROUP_MEMBERS(GroupId.class), KEY_GET(KeyVersion.class),
    KEY_REGISTER(PublicIdentity.class), KEY_GET_PUBLIC(ProfileGet.class), KEY_STATE(KeyState.class),
    KEY_STAGE(KeyStage.class), GROUP_KEY_COMMIT(KeyCommit.class), KEY_ALLOCATE_PREFIX(KeyVersion.class),
    KEY_BACKUP_GET(ProfileGet.class), KEY_BACKUP_PUT(KeyBackup.class),
    REPORT_CREATE(SpamReport.class), ADMIN_GET_USER(UserId.class),
    ADMIN_LIST_USERS(AdminUserList.class), ADMIN_CREATE_USER(AdminUserForm.class),
    ADMIN_UPDATE_USER(AdminUserForm.class), ADMIN_LOCK_USER(AdminModeration.class),
    ADMIN_UNLOCK_USER(UserId.class), ADMIN_DELETE_USER(AdminModeration.class),
    ADMIN_RESET_PASSWORD(AdminPassword.class), ADMIN_LIST_FRIENDS(AdminFriendPage.class),
    ADMIN_LOGIN_HISTORY(AdminHistoryPage.class), ADMIN_LIST_GROUPS(AdminGroupList.class),
    ADMIN_GET_GROUP(AdminGroupDetail.class), ADMIN_LIST_SPAM_REPORTS(AdminSpamList.class),
    ADMIN_GET_SPAM_REPORT(AdminSpamDetail.class), ADMIN_REVIEW_SPAM_REPORT(AdminSpamReview.class), ADMIN_LIST_NEW_USERS(AdminRegistrationStats.class), ADMIN_LIST_FRIEND_COUNTS(AdminFriendStats.class),
    ADMIN_LIST_ACTIVE_USERS(AdminActivityStats.class),
    ADMIN_GET_MONTHLY_STATISTICS(AdminMonthlyStats.class), ADMIN_GET_DASHBOARD_SUMMARY(AdminDashboardSummary.class),
    LLM_REWRITE(Rewrite.class), LLM_SUGGEST(Suggest.class);

    public record AdminGroupList(String keyword, String sortBy, String direction, long offset) {}
    public record AdminGroupDetail(long conversationId, long afterUserId) {}
    public record AdminSpamList(String keyword, String status, String sort, String from, String to, long offset) {}
    public record AdminSpamDetail(long reportId) {}
    public record AdminSpamReview(long reportId, String decision, String duration, String reason) {}

    public record AdminRegistrationStats(String keyword, String from, String to,
                                         String sortBy, String direction, long offset) {}
    public record AdminFriendStats(String keyword, String comparison, Long count,
                                  String sortBy, String direction, long offset) {}

    public record AdminActivityStats(String keyword, String from, String to, String comparison,
                                     Long count, String sortBy, String direction, long offset) {}
    public record AdminMonthlyStats(int year, String metric) {}
    public record AdminDashboardSummary() {}

    // Keep projections with user-entered text below the protocol frame limit.
    public static final int ADMIN_PAGE_SIZE = 10;

    private final Class<?> payloadType;

    DomainRequest(Class<?> payloadType) { this.payloadType = payloadType; }

    public Class<?> payloadType() { return payloadType; }

    public record Login(String identifier, String password, String role) {
        public Login(String identifier, String password) { this(identifier, password, "USER"); }
    }
    public record AdminUserList(String keyword, String status, String sortBy, String direction, int offset) {}
    public record AdminUserForm(Long userId, String username, String fullName, String email,
                                String address, String birthDate, String gender, String password) {}
    public record AdminModeration(long userId, String reason, String until) {}
    public record AdminPassword(long userId, String password) {}
    public record AdminFriendPage(long userId, int offset) {}
    public record AdminHistoryPage(Long userId, String keyword, String from, String to, boolean ascending, int offset) {}

    public record Register(String fullName, String username, String email, String password) {}
    public record Logout(String sessionToken) {}
    public record PasswordChange(String currentPassword, String newPassword) {}
    public record ResetRequest(String email) {}
    public record ResetConfirm(String requestId, String otp, String email, List<String> previousRequestIds) {
        // One five-minute code plus requests sent during its lifetime at one-minute intervals.
        public static final int MAX_REQUEST_IDS = 6;
    }
    public record ProfileGet() {}
    public record ProfileFriendGet(long friendId) {}
    public record ProfileUpdateRequest(String fullName, String address, String birthDate, String gender, String email) {}
    public record UserId(long userId) {}
    public record FriendRequestId(long requestId) {}
    public record SearchUsers(String keyword, int page, int pageSize) {}
    public record Send(long conversationId, String clientMessageId, String text) {}
    public record Sync(long conversationId, Long afterMessageId, int limit) {}
    public record ConversationList(Long afterConversationId, int limit) {}
    public record Hide(long conversationId, java.util.List<Long> messageIds) {}
    public record MessageSearch(Long conversationId, String term, Long beforeMessageId, int limit,
                                boolean includeEncrypted) {
        public MessageSearch(Long conversationId, String term, Long beforeMessageId, int limit) {
            this(conversationId, term, beforeMessageId, limit, false);
        }
    }
    public record History(long conversationId, Long beforeMessageId, int limit) {}
    public record GroupId(long conversationId) {}
    public record GroupCreate(String groupName, java.util.List<String> memberUsernames,boolean encrypted) {
        public GroupCreate(String groupName,java.util.List<String> memberUsernames) {this(groupName,memberUsernames,false);}
    }
    public record GroupRename(long conversationId, String groupName) {}
    public record GroupMember(long conversationId, long userId) {}
    public record KeyVersion(long conversationId, int keyVersion) {}
    public record PublicIdentity(String publicKey) {}
    public record KeyState(long conversationId, Long afterUserId) {}
    public record Envelope(long userId,String fingerprint,String wrappedKey) {}
    public record KeyStage(long conversationId,int keyVersion,long membershipRevision,String operationId,List<Envelope> envelopes) {}
    public record KeyCommit(long conversationId,int keyVersion,long membershipRevision,String operationId) {}
    public record KeyBackup(long revision,int formatVersion,String fingerprint,String blob) {}
    public record EncryptedSend(long conversationId,String clientMessageId,String ciphertext,String nonce,String algorithm,int keyVersion) {}
    public record SpamReport(long reportedUserId, Long messageId, String reason) {}
    public record Rewrite(String text) {}
    public record Suggest(String input, List<ChatContextMessage> context) {}
    public record ChatContextMessage(boolean mine, long senderId, String text) {}
}
