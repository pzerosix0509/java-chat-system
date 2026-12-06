package com.chatapp.user.navigation;

public enum UserRoute {
    LOGIN(
        "/fxml/user/login.fxml",
        "MyBrand - Đăng nhập"
    ),
    REGISTER(
        "/fxml/user/register.fxml",
        "MyBrand - Đăng ký"
    ),
    FORGOT_PASSWORD(
        "/fxml/user/forgot_password.fxml",
        "MyBrand - Quên mật khẩu"
    ),
    FORGOT_PASSWORD_OTP(
            "/fxml/user/forgot_password_otp.fxml",
            "MyBrand - Quên mật khẩu"
    ),
    FORGOT_SUCCESS(
        "/fxml/user/forgot_password_success.fxml",
        "MyBrand - Gửi email thành công"
    ),
    FORGOT_FAIL(
        "/fxml/user/forgot_password_fail.fxml",
        "MyBrand - Gửi email thất bại"
    ),
    MAIN_LAYOUT(
        "/fxml/user/main_layout.fxml",
        "MyBrand"
    ),
    CHAT(
        "/fxml/user/chat.fxml",
        "MyBrand - Tin nhắn"
    ),
    FRIENDS(
        "/fxml/user/friends.fxml",
        "MyBrand - Bạn bè"
    ),
    GROUPS(
        "/fxml/user/group_list.fxml",
        "MyBrand - Nhóm chat"
    ),
    PROFILE(
        "/fxml/user/profile.fxml",
        "MyBrand - Thông tin cá nhân"
    ),
    CHANGE_PASSWORD(
        "/fxml/user/change_password.fxml",
        "MyBrand - Đổi mật khẩu"
    ),
    SEARCH_USERS("/fxml/user/search_users.fxml", "MyBrand - Tìm người"),
    BLOCKED_USERS("/fxml/user/blocked_users.fxml", "MyBrand - Người đã block"),
    FRIEND_REQUESTS("/fxml/user/friend_requests.fxml", "MyBrand - Lời mời kết bạn"),
    ONLINE_FRIENDS("/fxml/user/online_friends.fxml", "MyBrand - Bạn bè online"),
    CHAT_SEARCH("/fxml/user/chat_search.fxml", "MyBrand - Tìm kiếm tin nhắn"),
    LLM_ASSIST("/fxml/user/llm_assist.fxml", "MyBrand - Trợ lý chat"),
    CREATE_GROUP("/fxml/user/create_group.fxml", "MyBrand - Tạo nhóm"),
    GROUP_SETTINGS("/fxml/user/group_settings.fxml", "MyBrand - Cài đặt nhóm"),
    GROUP_CHAT("/fxml/user/group_chat.fxml", "MyBrand - Chat nhóm"),
    SPAM_REPORT("/fxml/user/spam_report.fxml", "MyBrand - Báo cáo spam");

    private final String fxmlPath;
    private final String title;

    UserRoute(String fxmlPath, String title) {
        this.fxmlPath = fxmlPath;
        this.title = title;
    }

    public String getFxmlPath() {
        return fxmlPath;
    }

    public String getTitle() {
        return title;
    }
}
