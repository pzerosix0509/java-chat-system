-- Optional search/pagination test data.
-- Creates test_user_001..test_user_100 with the shared demo password.
-- Run only on an isolated development/demo database.
\set ON_ERROR_STOP on
\encoding UTF8

BEGIN;
SET LOCAL TIME ZONE 'UTC';

-- Same Argon2id hash used by 04_sample_data.sql.
INSERT INTO users (
    username, full_name, email, password_hash, status
)
SELECT
    'test_user_' || lpad(series.i::text, 3, '0'),
    'Test User ' || series.i,
    'test_user_' || lpad(series.i::text, 3, '0') || '@example.test',
    '$argon2id$v=19$m=65536,t=3,p=1$4zSHj8RYcNuR3Izdo60/7Q$52Wu7l3Mw+HhZBHLZVIvMCsnOxjNkicPlenE4wwjq4M',
    'ACTIVE'
FROM generate_series(1, 100) AS series(i)
ON CONFLICT (username) DO NOTHING;

INSERT INTO user_roles (user_id, role_id)
SELECT u.user_id, r.role_id
FROM users u
CROSS JOIN roles r
WHERE u.username LIKE 'test_user_%'
  AND r.role_code = 'USER'
ON CONFLICT (user_id, role_id) DO NOTHING;

COMMIT;
