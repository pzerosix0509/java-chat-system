ALTER TABLE users ADD COLUMN IF NOT EXISTS moderation_reason varchar(500),
    ADD COLUMN IF NOT EXISTS locked_until timestamptz;
