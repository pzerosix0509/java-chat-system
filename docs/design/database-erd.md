# ERD — Chat Application Database

> Sơ đồ được viết bằng Mermaid và phản ánh schema PostgreSQL hiện tại.

```mermaid
erDiagram
    roles {
        SMALLINT role_id PK
        VARCHAR role_code UK
        VARCHAR role_name
    }

    users {
        BIGINT user_id PK
        VARCHAR username UK
        VARCHAR full_name
        VARCHAR address
        DATE birth_date
        VARCHAR gender
        VARCHAR email UK
        VARCHAR password_hash
        VARCHAR status
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
        TIMESTAMPTZ deleted_at
    }

    user_roles {
        BIGINT user_id PK, FK
        SMALLINT role_id PK, FK
        TIMESTAMPTZ assigned_at
        BIGINT assigned_by FK
    }

    password_reset_tokens {
        BIGINT reset_id PK
        BIGINT user_id FK
        CHAR token_hash UK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ expires_at
        TIMESTAMPTZ used_at
    }

    login_history {
        BIGINT login_id PK
        BIGINT user_id FK
        VARCHAR username_snapshot
        VARCHAR full_name_snapshot
        VARCHAR login_status
        TIMESTAMPTZ occurred_at
        VARCHAR ip_address
        VARCHAR user_agent
    }

    user_sessions {
        UUID session_id PK
        BIGINT user_id FK
        TIMESTAMPTZ started_at
        TIMESTAMPTZ last_seen_at
        TIMESTAMPTZ ended_at
        VARCHAR ip_address
        VARCHAR device_info
    }

    friendships {
        BIGINT user_low_id PK, FK
        BIGINT user_high_id PK, FK
        TIMESTAMPTZ created_at
    }

    friend_requests {
        BIGINT request_id PK
        BIGINT sender_id FK
        BIGINT receiver_id FK
        VARCHAR status
        TIMESTAMPTZ created_at
        TIMESTAMPTZ responded_at
        BIGINT pending_low_id
        BIGINT pending_high_id
    }

    user_blocks {
        BIGINT blocker_id PK, FK
        BIGINT blocked_id PK, FK
        TIMESTAMPTZ created_at
    }

    conversations {
        BIGINT conversation_id PK
        VARCHAR conversation_type
        BIGINT created_by FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    direct_conversations {
        BIGINT conversation_id PK, FK
        BIGINT user_low_id FK
        BIGINT user_high_id FK
    }

    chat_groups {
        BIGINT conversation_id PK, FK
        VARCHAR group_name
        BIGINT created_by FK
        BOOLEAN encryption_enabled
        INTEGER current_key_version
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    conversation_members {
        BIGINT conversation_id PK, FK
        BIGINT user_id PK, FK
        VARCHAR member_role
        TIMESTAMPTZ joined_at
        TIMESTAMPTZ left_at
        BIGINT added_by FK
    }

    conversation_key_envelopes {
        BIGINT conversation_id PK, FK
        BIGINT user_id PK, FK
        INTEGER key_version PK
        VARCHAR key_algorithm
        BYTEA encrypted_key
        TIMESTAMPTZ created_at
    }

    messages {
        BIGINT message_id PK
        BIGINT conversation_id FK
        BIGINT sender_id FK
        VARCHAR message_type
        TEXT body_text
        BYTEA ciphertext
        BYTEA nonce
        VARCHAR encryption_algorithm
        INTEGER key_version
        TIMESTAMPTZ created_at
        TIMESTAMPTZ edited_at
        TIMESTAMPTZ deleted_at
        TSVECTOR search_vector
    }

    message_hidden_for {
        BIGINT message_id PK, FK
        BIGINT user_id PK, FK
        TIMESTAMPTZ hidden_at
    }

    conversation_clear_markers {
        BIGINT conversation_id PK, FK
        BIGINT user_id PK, FK
        TIMESTAMPTZ cleared_at
    }

    spam_reports {
        BIGINT report_id PK
        BIGINT reporter_id FK
        BIGINT reported_user_id FK
        BIGINT message_id FK
        VARCHAR reason
        TEXT details
        VARCHAR status
        TIMESTAMPTZ created_at
        BIGINT reviewed_by FK
        TIMESTAMPTZ reviewed_at
    }

    llm_usage_logs {
        BIGINT usage_id PK
        BIGINT user_id FK
        BIGINT conversation_id FK
        BIGINT source_message_id FK
        VARCHAR feature
        VARCHAR provider
        VARCHAR model_name
        INTEGER input_tokens
        INTEGER output_tokens
        VARCHAR status
        VARCHAR error_message
        TIMESTAMPTZ created_at
    }

    users ||--o{ user_roles : has
    roles ||--o{ user_roles : grants
    users o|--o{ user_roles : assigns
    users ||--o{ password_reset_tokens : requests
    users ||--o{ login_history : creates
    users ||--o{ user_sessions : opens
    users ||--o{ friendships : low_user
    users ||--o{ friendships : high_user
    users ||--o{ friend_requests : sends
    users ||--o{ friend_requests : receives
    users ||--o{ user_blocks : blocks
    users ||--o{ user_blocks : blocked_by
    users ||--o{ conversations : creates
    conversations ||--o| direct_conversations : is_direct
    conversations ||--o| chat_groups : is_group
    users ||--o{ conversation_members : joins
    conversations ||--o{ conversation_members : contains
    users o|--o{ conversation_members : adds
    conversation_members ||--o{ conversation_key_envelopes : receives
    conversation_members ||--o{ messages : sends
    messages ||--o{ message_hidden_for : hidden_for
    users ||--o{ message_hidden_for : hides
    conversation_members ||--o{ conversation_clear_markers : clears
    users ||--o{ spam_reports : reports
    users ||--o{ spam_reports : reported_user
    messages o|--o{ spam_reports : concerns
    users o|--o{ spam_reports : reviews
    users ||--o{ llm_usage_logs : uses
    conversations o|--o{ llm_usage_logs : context
    messages o|--o{ llm_usage_logs : source
```

## Ghi chú

- `friendships` lưu một cặp bạn bè duy nhất bằng `user_low_id < user_high_id`.
- `conversation_members` là bảng trung gian giữa `users` và `conversations`.
- `messages` tham chiếu `(conversation_id, sender_id)` để đảm bảo người gửi thuộc hội thoại.
- `direct_conversations` và `chat_groups` là hai loại chi tiết của `conversations`.
- `v_user_friend_counts` là view thống kê nên không biểu diễn như một bảng vật lý.
- `search_vector` dùng cho PostgreSQL full-text search; không tìm được nội dung E2EE vì server chỉ lưu ciphertext.
