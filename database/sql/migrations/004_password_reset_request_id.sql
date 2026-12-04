BEGIN;

ALTER TABLE password_reset_tokens ADD COLUMN IF NOT EXISTS request_id UUID;
CREATE UNIQUE INDEX IF NOT EXISTS idx_reset_request_id ON password_reset_tokens(request_id);

COMMIT;
