-- Baseline DDL from commit 22d21a4, before DATA-01 working changes.
-- PostgreSQL 16+ database bootstrap.
-- PostgreSQL has no CREATE DATABASE IF NOT EXISTS and CREATE DATABASE cannot
-- run inside a transaction. Create this database once from the postgres DB:
--   CREATE DATABASE chat_app_db;
-- Then connect IntelliJ/psql to chat_app_db before running the other files.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP(6);
    RETURN NEW;
END;
$$;

CREATE TABLE IF NOT EXISTS roles (
    role_id SMALLINT GENERATED ALWAYS AS IDENTITY,
    role_code VARCHAR(30) NOT NULL,
    role_name VARCHAR(80) NOT NULL,
    PRIMARY KEY (role_id),
    CONSTRAINT uq_roles_code UNIQUE (role_code)
);

CREATE TABLE IF NOT EXISTS users (
    user_id BIGINT GENERATED ALWAYS AS IDENTITY,
    username VARCHAR(50) NOT NULL,
    full_name VARCHAR(150) NOT NULL,
    address VARCHAR(255),
    birth_date DATE,
    gender VARCHAR(20) NOT NULL DEFAULT 'PREFER_NOT_TO_SAY',
    email VARCHAR(254) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    deleted_at TIMESTAMPTZ(6),
    PRIMARY KEY (user_id),
    CONSTRAINT uq_users_username UNIQUE (username),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT chk_users_gender CHECK (gender IN ('MALE','FEMALE','OTHER','PREFER_NOT_TO_SAY')),
    CONSTRAINT chk_users_status CHECK (status IN ('ACTIVE','LOCKED','DELETED')),
    CONSTRAINT chk_users_deleted_at CHECK (
      (status = 'DELETED' AND deleted_at IS NOT NULL)
      OR (status <> 'DELETED' AND deleted_at IS NULL)
    )
);

CREATE INDEX IF NOT EXISTS idx_users_full_name ON users(full_name);
CREATE INDEX IF NOT EXISTS idx_users_status_created ON users(status, created_at);
CREATE INDEX IF NOT EXISTS idx_users_created_at ON users(created_at);

CREATE TABLE IF NOT EXISTS user_roles (
    user_id BIGINT NOT NULL,
    role_id SMALLINT NOT NULL,
    assigned_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    assigned_by BIGINT,
    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_user_role_role FOREIGN KEY (role_id) REFERENCES roles(role_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_user_role_assigner FOREIGN KEY (assigned_by) REFERENCES users(user_id) ON DELETE SET NULL ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_user_roles_role ON user_roles(role_id, user_id);

INSERT INTO roles(role_code, role_name) VALUES
  ('USER', 'Người sử dụng'), ('ADMIN', 'Quản trị viên')
ON CONFLICT (role_code) DO NOTHING;

CREATE TABLE IF NOT EXISTS password_reset_tokens (
    reset_id BIGINT GENERATED ALWAYS AS IDENTITY,
    user_id BIGINT NOT NULL,
    token_hash CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMPTZ(6) NOT NULL,
    used_at TIMESTAMPTZ(6),
    PRIMARY KEY (reset_id),
    CONSTRAINT uq_password_reset_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_reset_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_reset_expiry CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_reset_user_expiry ON password_reset_tokens(user_id, expires_at, used_at);

CREATE TABLE IF NOT EXISTS login_history (
    login_id BIGINT GENERATED ALWAYS AS IDENTITY,
    user_id BIGINT NOT NULL,
    username_snapshot VARCHAR(50) NOT NULL,
    full_name_snapshot VARCHAR(150) NOT NULL,
    login_status VARCHAR(10) NOT NULL,
    occurred_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ip_address VARCHAR(45),
    user_agent VARCHAR(500),
    PRIMARY KEY (login_id),
    CONSTRAINT chk_login_status CHECK (login_status IN ('SUCCESS','FAILED','LOCKED')),
    CONSTRAINT fk_login_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_login_time ON login_history(occurred_at);
CREATE INDEX IF NOT EXISTS idx_login_user_time ON login_history(user_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_login_username_time ON login_history(username_snapshot, occurred_at);

CREATE TABLE IF NOT EXISTS user_sessions (
    session_id UUID NOT NULL DEFAULT gen_random_uuid(),
    user_id BIGINT NOT NULL,
    started_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_seen_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ended_at TIMESTAMPTZ(6),
    ip_address VARCHAR(45),
    device_info VARCHAR(500),
    PRIMARY KEY (session_id),
    CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_session_times CHECK (last_seen_at >= started_at AND (ended_at IS NULL OR ended_at >= started_at))
);

CREATE INDEX IF NOT EXISTS idx_sessions_user_started ON user_sessions(user_id, started_at);
CREATE INDEX IF NOT EXISTS idx_sessions_presence ON user_sessions(user_id, ended_at, last_seen_at);
CREATE INDEX IF NOT EXISTS idx_sessions_started ON user_sessions(started_at);

DROP TRIGGER IF EXISTS trg_users_updated_at ON users;
CREATE TRIGGER trg_users_updated_at
BEFORE UPDATE ON users
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE IF NOT EXISTS friendships (
    user_low_id BIGINT NOT NULL,
    user_high_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_low_id, user_high_id),
    CONSTRAINT fk_friend_low FOREIGN KEY (user_low_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_friend_high FOREIGN KEY (user_high_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_friend_order CHECK (user_low_id < user_high_id)
);

CREATE INDEX IF NOT EXISTS idx_friendships_high ON friendships(user_high_id);

CREATE TABLE IF NOT EXISTS friend_requests (
    request_id BIGINT GENERATED ALWAYS AS IDENTITY,
    sender_id BIGINT NOT NULL,
    receiver_id BIGINT NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    responded_at TIMESTAMPTZ(6),
    pending_low_id BIGINT GENERATED ALWAYS AS
      (CASE WHEN status = 'PENDING' THEN LEAST(sender_id, receiver_id) ELSE NULL END) STORED,
    pending_high_id BIGINT GENERATED ALWAYS AS
      (CASE WHEN status = 'PENDING' THEN GREATEST(sender_id, receiver_id) ELSE NULL END) STORED,
    PRIMARY KEY (request_id),
    CONSTRAINT uq_one_pending_request_per_pair UNIQUE (pending_low_id, pending_high_id),
    CONSTRAINT chk_friend_request_status CHECK (status IN ('PENDING','ACCEPTED','REJECTED','CANCELLED')),
    CONSTRAINT chk_friend_req_not_self CHECK (sender_id <> receiver_id),
    CONSTRAINT fk_friend_req_sender FOREIGN KEY (sender_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_friend_req_receiver FOREIGN KEY (receiver_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_friend_req_receiver ON friend_requests(receiver_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_friend_req_sender ON friend_requests(sender_id, status, created_at);

CREATE TABLE IF NOT EXISTS user_blocks (
    blocker_id BIGINT NOT NULL,
    blocked_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT fk_block_blocker FOREIGN KEY (blocker_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_block_blocked FOREIGN KEY (blocked_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_block_not_self CHECK (blocker_id <> blocked_id)
);

CREATE INDEX IF NOT EXISTS idx_blocks_blocked ON user_blocks(blocked_id, blocker_id);

CREATE TABLE IF NOT EXISTS conversations (
    conversation_id BIGINT GENERATED ALWAYS AS IDENTITY,
    conversation_type VARCHAR(10) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (conversation_id),
    CONSTRAINT chk_conversation_type CHECK (conversation_type IN ('DIRECT','GROUP')),
    CONSTRAINT fk_conversation_creator FOREIGN KEY (created_by) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_conversations_type_created ON conversations(conversation_type, created_at);

CREATE TABLE IF NOT EXISTS direct_conversations (
    conversation_id BIGINT NOT NULL,
    user_low_id BIGINT NOT NULL,
    user_high_id BIGINT NOT NULL,
    PRIMARY KEY (conversation_id),
    CONSTRAINT uq_direct_pair UNIQUE (user_low_id, user_high_id),
    CONSTRAINT fk_direct_conversation FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_direct_low FOREIGN KEY (user_low_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_direct_high FOREIGN KEY (user_high_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_direct_pair_order CHECK (user_low_id < user_high_id)
);

CREATE TABLE IF NOT EXISTS chat_groups (
    conversation_id BIGINT NOT NULL,
    group_name VARCHAR(150) NOT NULL,
    created_by BIGINT NOT NULL,
    encryption_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    current_key_version INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (conversation_id),
    CONSTRAINT fk_group_conversation FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_group_creator FOREIGN KEY (created_by) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_group_key_version CHECK ((encryption_enabled = FALSE AND current_key_version = 0) OR (encryption_enabled = TRUE AND current_key_version >= 1))
);

CREATE INDEX IF NOT EXISTS idx_groups_name ON chat_groups(group_name);
CREATE INDEX IF NOT EXISTS idx_groups_created ON chat_groups(created_at);

CREATE TABLE IF NOT EXISTS conversation_members (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    member_role VARCHAR(10) NOT NULL DEFAULT 'MEMBER',
    joined_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at TIMESTAMPTZ(6),
    added_by BIGINT,
    PRIMARY KEY (conversation_id, user_id),
    CONSTRAINT chk_member_role CHECK (member_role IN ('MEMBER','ADMIN')),
    CONSTRAINT fk_member_conversation FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_member_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_member_added_by FOREIGN KEY (added_by) REFERENCES users(user_id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT chk_member_times CHECK (left_at IS NULL OR left_at >= joined_at)
);

CREATE INDEX IF NOT EXISTS idx_members_user_active ON conversation_members(user_id, left_at, conversation_id);
CREATE INDEX IF NOT EXISTS idx_members_conversation_role ON conversation_members(conversation_id, member_role, left_at);

CREATE TABLE IF NOT EXISTS conversation_key_envelopes (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    key_version INTEGER NOT NULL,
    key_algorithm VARCHAR(80) NOT NULL,
    encrypted_key BYTEA NOT NULL,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (conversation_id, user_id, key_version),
    CONSTRAINT fk_key_member FOREIGN KEY (conversation_id, user_id) REFERENCES conversation_members(conversation_id, user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_key_envelopes_user ON conversation_key_envelopes(user_id, conversation_id, key_version);

DROP TRIGGER IF EXISTS trg_conversations_updated_at ON conversations;
CREATE TRIGGER trg_conversations_updated_at
BEFORE UPDATE ON conversations
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_chat_groups_updated_at ON chat_groups;
CREATE TRIGGER trg_chat_groups_updated_at
BEFORE UPDATE ON chat_groups
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE IF NOT EXISTS messages (
    message_id BIGINT GENERATED ALWAYS AS IDENTITY,
    conversation_id BIGINT NOT NULL,
    sender_id BIGINT NOT NULL,
    message_type VARCHAR(10) NOT NULL DEFAULT 'TEXT',
    body_text TEXT,
    ciphertext BYTEA,
    nonce BYTEA,
    encryption_algorithm VARCHAR(80),
    key_version INTEGER,
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    edited_at TIMESTAMPTZ(6),
    deleted_at TIMESTAMPTZ,
    search_vector TSVECTOR GENERATED ALWAYS AS (
      to_tsvector('simple', coalesce(body_text, ''))
    ) STORED,
    PRIMARY KEY (message_id),
    CONSTRAINT chk_message_type CHECK (message_type IN ('TEXT','SYSTEM')),
    CONSTRAINT fk_message_sender_membership FOREIGN KEY (conversation_id, sender_id) REFERENCES conversation_members(conversation_id, user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT chk_message_content CHECK (
      (ciphertext IS NULL AND body_text IS NOT NULL AND nonce IS NULL AND key_version IS NULL)
      OR (ciphertext IS NOT NULL AND body_text IS NULL AND nonce IS NOT NULL AND encryption_algorithm IS NOT NULL AND key_version IS NOT NULL)
    ),
    CONSTRAINT chk_message_edit_time CHECK (edited_at IS NULL OR edited_at >= created_at),
    CONSTRAINT chk_message_delete_time CHECK (deleted_at IS NULL OR deleted_at >= created_at)
);

CREATE INDEX IF NOT EXISTS idx_messages_conversation_time ON messages(conversation_id, created_at, message_id);
CREATE INDEX IF NOT EXISTS idx_messages_sender_time ON messages(sender_id, created_at);
CREATE INDEX IF NOT EXISTS idx_messages_search ON messages USING GIN(search_vector);

CREATE TABLE IF NOT EXISTS message_hidden_for (
    message_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    hidden_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (message_id, user_id),
    CONSTRAINT fk_hidden_message FOREIGN KEY (message_id) REFERENCES messages(message_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_hidden_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_hidden_user ON message_hidden_for(user_id, hidden_at);

CREATE TABLE IF NOT EXISTS conversation_clear_markers (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    cleared_at TIMESTAMPTZ(6) NOT NULL,
    PRIMARY KEY (conversation_id, user_id),
    CONSTRAINT fk_clear_member FOREIGN KEY (conversation_id, user_id) REFERENCES conversation_members(conversation_id, user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE TABLE IF NOT EXISTS spam_reports (
    report_id BIGINT GENERATED ALWAYS AS IDENTITY,
    reporter_id BIGINT NOT NULL,
    reported_user_id BIGINT NOT NULL,
    message_id BIGINT,
    reason VARCHAR(120) NOT NULL DEFAULT 'SPAM',
    details TEXT,
    status VARCHAR(10) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_by BIGINT,
    reviewed_at TIMESTAMPTZ(6),
    PRIMARY KEY (report_id),
    CONSTRAINT chk_report_status CHECK (status IN ('OPEN','REVIEWED','DISMISSED','ACTIONED')),
    CONSTRAINT fk_report_reporter FOREIGN KEY (reporter_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_report_reported FOREIGN KEY (reported_user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_report_message FOREIGN KEY (message_id) REFERENCES messages(message_id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_report_reviewer FOREIGN KEY (reviewed_by) REFERENCES users(user_id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT chk_report_not_self CHECK (reporter_id <> reported_user_id),
    CONSTRAINT chk_report_review_time CHECK (reviewed_at IS NULL OR reviewed_at >= created_at)
);

CREATE INDEX IF NOT EXISTS idx_reports_time ON spam_reports(created_at);
CREATE INDEX IF NOT EXISTS idx_reports_reported_user ON spam_reports(reported_user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_reports_status_time ON spam_reports(status, created_at);
CREATE INDEX IF NOT EXISTS idx_reports_reporter ON spam_reports(reporter_id, created_at);

CREATE TABLE IF NOT EXISTS llm_usage_logs (
    usage_id BIGINT GENERATED ALWAYS AS IDENTITY,
    user_id BIGINT NOT NULL,
    conversation_id BIGINT,
    source_message_id BIGINT,
    feature VARCHAR(20) NOT NULL,
    provider VARCHAR(80),
    model_name VARCHAR(120),
    input_tokens INTEGER,
    output_tokens INTEGER,
    status VARCHAR(10) NOT NULL,
    error_message VARCHAR(500),
    created_at TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (usage_id),
    CONSTRAINT chk_llm_feature CHECK (feature IN ('REWRITE','SUGGEST_REPLY','OTHER')),
    CONSTRAINT chk_llm_status CHECK (status IN ('SUCCESS','FAILED')),
    CONSTRAINT fk_llm_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_llm_conversation FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE SET NULL ON UPDATE RESTRICT,
    CONSTRAINT fk_llm_source_message FOREIGN KEY (source_message_id) REFERENCES messages(message_id) ON DELETE SET NULL ON UPDATE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_llm_user_time ON llm_usage_logs(user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_llm_conversation ON llm_usage_logs(conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_llm_source_message ON llm_usage_logs(source_message_id);

CREATE OR REPLACE VIEW v_user_friend_counts AS
SELECT
    u.user_id,
    COALESCE(d.direct_friends_count, 0) AS direct_friends_count,
    COALESCE(f.friends_of_friends_count, 0) AS friends_of_friends_count,
    COALESCE(d.direct_friends_count, 0) + COALESCE(f.friends_of_friends_count, 0) AS network_size_including_friends_of_friends
FROM users u
LEFT JOIN (
    SELECT edge.user_id, COUNT(*) AS direct_friends_count
    FROM (
        SELECT user_low_id AS user_id, user_high_id AS friend_id FROM friendships
        UNION ALL
        SELECT user_high_id AS user_id, user_low_id AS friend_id FROM friendships
    ) edge
    GROUP BY edge.user_id
) d ON d.user_id = u.user_id
LEFT JOIN (
    SELECT first_edge.user_id, COUNT(DISTINCT second_edge.friend_id) AS friends_of_friends_count
    FROM (
        SELECT user_low_id AS user_id, user_high_id AS friend_id FROM friendships
        UNION ALL
        SELECT user_high_id AS user_id, user_low_id AS friend_id FROM friendships
    ) first_edge
    JOIN (
        SELECT user_low_id AS user_id, user_high_id AS friend_id FROM friendships
        UNION ALL
        SELECT user_high_id AS user_id, user_low_id AS friend_id FROM friendships
    ) second_edge ON second_edge.user_id = first_edge.friend_id
    LEFT JOIN (
        SELECT user_low_id AS user_id, user_high_id AS friend_id FROM friendships
        UNION ALL
        SELECT user_high_id AS user_id, user_low_id AS friend_id FROM friendships
    ) direct_edge ON direct_edge.user_id = first_edge.user_id AND direct_edge.friend_id = second_edge.friend_id
    WHERE second_edge.friend_id <> first_edge.user_id AND direct_edge.friend_id IS NULL
    GROUP BY first_edge.user_id
) f ON f.user_id = u.user_id
WHERE u.status <> 'DELETED';
