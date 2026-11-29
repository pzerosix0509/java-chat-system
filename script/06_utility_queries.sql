-- Read-only verification, report samples use explicit UTC boundaries.
\set ON_ERROR_STOP on
SET TIME ZONE 'UTC';
SELECT count(*) AS application_tables FROM information_schema.tables
WHERE table_schema = 'public' AND table_type = 'BASE TABLE';
SELECT u.username, r.role_code FROM users u
JOIN user_roles ur USING (user_id) JOIN roles r USING (role_id) ORDER BY u.username;
SELECT u.username, v.* FROM v_user_friend_counts v JOIN users u USING (user_id)
ORDER BY u.username;
-- Registration chart: one point per month, including zero months.
WITH months AS (SELECT generate_series(
    TIMESTAMPTZ '2026-01-01T00:00:00Z', TIMESTAMPTZ '2026-12-01T00:00:00Z', INTERVAL '1 month') AS month)
SELECT m.month, count(u.user_id) AS registered_users FROM months m
LEFT JOIN users u ON u.created_at >= m.month AND u.created_at < m.month + INTERVAL '1 month'
GROUP BY m.month ORDER BY m.month;
-- Activity chart counts distinct users, not number of sessions.
SELECT date_trunc('month', started_at) AS month, count(DISTINCT user_id) AS active_users
FROM user_sessions GROUP BY 1 ORDER BY 1;
-- A8 example: parameter boundaries belong in PreparedStatement in the DAO.
WITH bounds AS (SELECT TIMESTAMPTZ '2026-11-01T00:00:00Z' AS lo,
    TIMESTAMPTZ '2026-12-01T00:00:00Z' AS hi),
opens AS (SELECT user_id, count(*) AS app_open_count FROM user_sessions, bounds
    WHERE started_at >= lo AND started_at < hi GROUP BY user_id),
chats AS (SELECT m.sender_id AS user_id, count(*) AS messages_sent,
    count(DISTINCT CASE WHEN c.conversation_type = 'DIRECT'
        THEN CASE WHEN d.user_low_id = m.sender_id THEN d.user_high_id ELSE d.user_low_id END END) AS people_chatted_with,
    count(DISTINCT CASE WHEN c.conversation_type = 'GROUP' THEN m.conversation_id END) AS groups_chatted_in
    FROM messages m JOIN conversations c USING (conversation_id)
    LEFT JOIN direct_conversations d USING (conversation_id), bounds
    WHERE m.created_at >= lo AND m.created_at < hi GROUP BY m.sender_id)
SELECT u.username, coalesce(o.app_open_count,0) AS app_open_count,
    coalesce(c.people_chatted_with,0) AS people_chatted_with,
    coalesce(c.groups_chatted_in,0) AS groups_chatted_in,
    coalesce(o.app_open_count,0) + coalesce(c.messages_sent,0) AS activity_count
FROM users u LEFT JOIN opens o USING (user_id) LEFT JOIN chats c USING (user_id)
WHERE o.user_id IS NOT NULL OR c.user_id IS NOT NULL ORDER BY u.username;
