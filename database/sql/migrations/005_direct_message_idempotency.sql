-- CHAT-01: existing rows retain NULL keys; PostgreSQL permits multiple NULLs.
BEGIN;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS client_message_id VARCHAR(128);
CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_sender_client ON messages(sender_id, client_message_id);
COMMIT;
