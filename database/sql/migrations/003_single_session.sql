\set ON_ERROR_STOP on
BEGIN;
LOCK TABLE users, user_sessions IN SHARE ROW EXCLUSIVE MODE;
ALTER TABLE user_sessions ADD COLUMN IF NOT EXISTS login_role VARCHAR(10) NOT NULL DEFAULT 'USER'
    CONSTRAINT chk_session_role CHECK (login_role IN ('USER','ADMIN'));

-- AUTH-01 stored no login role. Older sessions can never acquire ADMIN during migration.
WITH ranked AS (
    SELECT session_id, row_number() OVER (
        PARTITION BY user_id ORDER BY started_at DESC, session_id DESC
    ) AS position FROM user_sessions WHERE ended_at IS NULL
)
UPDATE user_sessions s SET ended_at = GREATEST(started_at, clock_timestamp())
FROM ranked r, users u WHERE s.session_id = r.session_id AND s.user_id = u.user_id
AND (r.position > 1 OR u.status <> 'ACTIVE');
CREATE UNIQUE INDEX IF NOT EXISTS uq_sessions_one_open ON user_sessions(user_id) WHERE ended_at IS NULL;

CREATE OR REPLACE FUNCTION revoke_disabled_account_sessions() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE user_sessions SET ended_at = GREATEST(started_at, clock_timestamp())
    WHERE user_id = NEW.user_id AND ended_at IS NULL;
    PERFORM pg_notify('account_disabled', NEW.user_id::text);
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_revoke_disabled_sessions ON users;
CREATE TRIGGER trg_revoke_disabled_sessions AFTER UPDATE OF status ON users
FOR EACH ROW WHEN (NEW.status <> 'ACTIVE' AND OLD.status IS DISTINCT FROM NEW.status)
EXECUTE FUNCTION revoke_disabled_account_sessions();
COMMIT;
