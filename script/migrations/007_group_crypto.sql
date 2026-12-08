BEGIN;
ALTER TABLE chat_groups ADD COLUMN IF NOT EXISTS rotation_pending BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE chat_groups ADD COLUMN IF NOT EXISTS membership_revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE chat_groups DROP CONSTRAINT IF EXISTS chk_group_key_version;
ALTER TABLE chat_groups ADD CONSTRAINT chk_group_key_version CHECK (
 (NOT encryption_enabled AND current_key_version=0 AND NOT rotation_pending)
 OR (encryption_enabled AND (current_key_version>=1 OR (current_key_version=0 AND rotation_pending))));

CREATE TABLE IF NOT EXISTS group_nonce_prefixes (
    conversation_id BIGINT NOT NULL REFERENCES chat_groups(conversation_id),
    key_version INTEGER NOT NULL CHECK (key_version > 0),
    prefix BIGINT NOT NULL CHECK (prefix BETWEEN 0 AND 4294967295),
    user_id BIGINT NOT NULL REFERENCES users(user_id),
    PRIMARY KEY (conversation_id,key_version,prefix)
);
CREATE TABLE IF NOT EXISTS identity_backups (
    user_id BIGINT PRIMARY KEY REFERENCES users(user_id),
    fingerprint VARCHAR(64) NOT NULL,
    format_version INTEGER NOT NULL CHECK (format_version=1),
    blob BYTEA NOT NULL CHECK (octet_length(blob) BETWEEN 1 AND 32000),
    revision BIGINT NOT NULL CHECK (revision>0)
);
CREATE TABLE IF NOT EXISTS group_key_staging (
    conversation_id BIGINT NOT NULL REFERENCES chat_groups(conversation_id),
    operation_id UUID NOT NULL,
    actor_id BIGINT NOT NULL REFERENCES users(user_id),
    expected_version INTEGER NOT NULL,
    expected_revision BIGINT NOT NULL,
    user_id BIGINT NOT NULL REFERENCES users(user_id),
    fingerprint VARCHAR(64) NOT NULL,
    wrapped_key BYTEA NOT NULL CHECK (octet_length(wrapped_key)=384),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (conversation_id,operation_id,user_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_group_nonce ON messages(conversation_id,key_version,nonce)
 WHERE encryption_algorithm='AES-256-GCM-V1';
COMMIT;
