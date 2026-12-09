-- Demo seed data for chat_app_db.
-- Run after schema is imported:
--   psql -h localhost -U chat_app -d chat_app_db -f database/sql/seed.sql
--
-- Demo password for all seeded accounts: ChatTest@2026
-- (Argon2id hash generated from the project's PasswordHasher)

BEGIN;

-- Users
INSERT INTO users (username, full_name, address, birth_date, gender, email, password_hash, status)
VALUES
  ('admin',   'System Admin',  'HCM City', '2000-01-01', 'OTHER', 'admin@example.test',   '$argon2id$v=19$m=65536,t=3,p=1$XJ3igXG2Ru8r7gWg5e7E1g$MUVTPT29Kg+igeaZdmUFtJwYpFtckh+6WtW0GgsHVf4', 'ACTIVE'),
  ('alice',   'Alice Nguyen',  'HCM City', '2003-05-10', 'FEMALE','alice@example.test',   '$argon2id$v=19$m=65536,t=3,p=1$XJ3igXG2Ru8r7gWg5e7E1g$MUVTPT29Kg+igeaZdmUFtJwYpFtckh+6WtW0GgsHVf4', 'ACTIVE'),
  ('bob',     'Bob Tran',      'Ha Noi',   '2003-08-20', 'MALE',  'bob@example.test',     '$argon2id$v=19$m=65536,t=3,p=1$XJ3igXG2Ru8r7gWg5e7E1g$MUVTPT29Kg+igeaZdmUFtJwYpFtckh+6WtW0GgsHVf4', 'ACTIVE'),
  ('charlie', 'Charlie Le',    'Da Nang',  '2002-12-01', 'MALE',  'charlie@example.test', '$argon2id$v=19$m=65536,t=3,p=1$XJ3igXG2Ru8r7gWg5e7E1g$MUVTPT29Kg+igeaZdmUFtJwYpFtckh+6WtW0GgsHVf4', 'ACTIVE'),
  ('dora',    'Dora Pham',     'Can Tho',  '2004-03-15', 'FEMALE','dora@example.test',    '$argon2id$v=19$m=65536,t=3,p=1$XJ3igXG2Ru8r7gWg5e7E1g$MUVTPT29Kg+igeaZdmUFtJwYpFtckh+6WtW0GgsHVf4', 'ACTIVE')
ON CONFLICT (username) DO NOTHING;

-- Roles
INSERT INTO user_roles (user_id, role_id)
SELECT u.user_id, r.role_id
FROM users u
JOIN roles r ON r.role_code = CASE WHEN u.username = 'admin' THEN 'ADMIN' ELSE 'USER' END
WHERE u.username IN ('admin','alice','bob','charlie','dora')
ON CONFLICT DO NOTHING;

-- Friend requests / friendships (alice-bob accepted; others direct friendships for demo)
INSERT INTO friend_requests (sender_id, receiver_id, status, created_at, responded_at)
SELECT a.user_id, b.user_id, 'ACCEPTED', CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6)
FROM users a, users b
WHERE (a.username='alice' AND b.username='bob')
  AND NOT EXISTS (
    SELECT 1 FROM friend_requests fr
    WHERE fr.sender_id = a.user_id AND fr.receiver_id = b.user_id AND fr.status = 'ACCEPTED'
  );

INSERT INTO friendships (user_low_id, user_high_id, created_at)
SELECT LEAST(a.user_id,b.user_id), GREATEST(a.user_id,b.user_id), CURRENT_TIMESTAMP(6)
FROM users a, users b
WHERE (a.username='alice' AND b.username='bob')
   OR (a.username='alice' AND b.username='charlie')
   OR (a.username='bob'   AND b.username='charlie')
ON CONFLICT DO NOTHING;

-- Direct conversation: alice <-> bob
DO $$
DECLARE
  alice_id BIGINT; bob_id BIGINT; conv_id BIGINT;
BEGIN
  SELECT user_id INTO alice_id FROM users WHERE username='alice';
  SELECT user_id INTO bob_id FROM users WHERE username='bob';
  IF alice_id IS NULL OR bob_id IS NULL THEN RETURN; END IF;

  SELECT conversation_id INTO conv_id
  FROM direct_conversations
  WHERE user_low_id = LEAST(alice_id,bob_id) AND user_high_id = GREATEST(alice_id,bob_id);

  IF conv_id IS NULL THEN
    INSERT INTO conversations (conversation_type, created_by)
    VALUES ('DIRECT', alice_id) RETURNING conversation_id INTO conv_id;

    INSERT INTO direct_conversations (conversation_id, user_low_id, user_high_id)
    VALUES (conv_id, LEAST(alice_id,bob_id), GREATEST(alice_id,bob_id));

    INSERT INTO conversation_members (conversation_id, user_id, added_by)
    VALUES (conv_id, alice_id, alice_id), (conv_id, bob_id, alice_id)
    ON CONFLICT DO NOTHING;
  END IF;

  IF NOT EXISTS (SELECT 1 FROM messages WHERE conversation_id = conv_id) THEN
    INSERT INTO messages (conversation_id, sender_id, client_message_id, body_text, created_at)
    VALUES
      (conv_id, alice_id, 'seed-dm-1', 'Chao Bob!',     CURRENT_TIMESTAMP(6) - INTERVAL '5 minutes'),
      (conv_id, bob_id,   'seed-dm-2', 'Chao Alice, minh online day.', CURRENT_TIMESTAMP(6) - INTERVAL '4 minutes'),
      (conv_id, alice_id, 'seed-dm-3', 'Ok, test chat 1-1 nhe.', CURRENT_TIMESTAMP(6) - INTERVAL '3 minutes');
  END IF;
END $$;

-- Group: "Nhom hoc tap" (alice owner/admin, bob + charlie members)
DO $$
DECLARE
  alice_id BIGINT; bob_id BIGINT; charlie_id BIGINT; conv_id BIGINT;
BEGIN
  SELECT user_id INTO alice_id FROM users WHERE username='alice';
  SELECT user_id INTO bob_id FROM users WHERE username='bob';
  SELECT user_id INTO charlie_id FROM users WHERE username='charlie';
  IF alice_id IS NULL OR bob_id IS NULL OR charlie_id IS NULL THEN RETURN; END IF;

  SELECT g.conversation_id INTO conv_id
  FROM chat_groups g
  JOIN conversations c ON c.conversation_id = g.conversation_id
  WHERE g.group_name = 'Nhom hoc tap' AND c.created_by = alice_id
  LIMIT 1;

  IF conv_id IS NULL THEN
    INSERT INTO conversations (conversation_type, created_by)
    VALUES ('GROUP', alice_id) RETURNING conversation_id INTO conv_id;

    INSERT INTO chat_groups (conversation_id, group_name, created_by)
    VALUES (conv_id, 'Nhom hoc tap', alice_id);

    INSERT INTO conversation_members (conversation_id, user_id, member_role, added_by)
    VALUES
      (conv_id, alice_id,   'ADMIN',  alice_id),
      (conv_id, bob_id,     'MEMBER', alice_id),
      (conv_id, charlie_id, 'MEMBER', alice_id)
    ON CONFLICT DO NOTHING;
  END IF;

  IF NOT EXISTS (SELECT 1 FROM messages WHERE conversation_id = conv_id) THEN
    INSERT INTO messages (conversation_id, sender_id, client_message_id, body_text, created_at)
    VALUES
      (conv_id, alice_id,   'seed-g-1', 'Chao ca nhom!', CURRENT_TIMESTAMP(6) - INTERVAL '10 minutes'),
      (conv_id, bob_id,     'seed-g-2', 'Chao Alice, minh vao roi.', CURRENT_TIMESTAMP(6) - INTERVAL '9 minutes'),
      (conv_id, charlie_id, 'seed-g-3', 'Hello moi nguoi.', CURRENT_TIMESTAMP(6) - INTERVAL '8 minutes');
  END IF;
END $$;

-- Sample login history
INSERT INTO login_history (user_id, username_snapshot, full_name_snapshot, login_status, occurred_at, ip_address)
SELECT u.user_id, u.username, u.full_name, 'SUCCESS', CURRENT_TIMESTAMP(6) - INTERVAL '1 hour', '127.0.0.1'
FROM users u
WHERE u.username IN ('alice','bob','admin')
  AND NOT EXISTS (SELECT 1 FROM login_history lh WHERE lh.user_id = u.user_id AND lh.login_status='SUCCESS');

COMMIT;
