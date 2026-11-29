-- DATA-01 demo dataset. Shared password: DemoChat@2026.
-- Run only on an isolated development/demo DB. Replays preserve existing rows.
\set ON_ERROR_STOP on
\encoding UTF8

BEGIN;
SET LOCAL TIME ZONE 'UTC';

-- Hai lần chạy seed đồng thời sẽ lần lượt thực hiện.
SELECT pg_advisory_xact_lock(20261129, 9);

INSERT INTO roles (role_code, role_name)
VALUES
    ('USER', 'Người sử dụng'),
    ('ADMIN', 'Quản trị viên')
ON CONFLICT (role_code) DO NOTHING;

DO $seed$
DECLARE
    -- Mật khẩu demo: DemoChat@2026
    v_hash CONSTANT TEXT :=
        '$argon2id$v=19$m=65536,t=3,p=1$4zSHj8RYcNuR3Izdo60/7Q$52Wu7l3Mw+HhZBHLZVIvMCsnOxjNkicPlenE4wwjq4M';

    v_admin BIGINT;
    v_an BIGINT;
    v_binh BIGINT;
    v_chi BIGINT;
    v_locked BIGINT;

    v_direct BIGINT;
    v_group BIGINT;
    v_spam_message BIGINT;
    v_crypto BIGINT;
BEGIN
    -- 1. Tạo tài khoản trước để các bảng sau có thể tham chiếu.
    -- ID được PostgreSQL tự sinh.
    -- Public key được đăng ký bởi client qua luồng SEC-01.
    INSERT INTO users (
        username, full_name, email, password_hash,
        gender, status, created_at
    )
    VALUES
        (
            'demo_admin', 'Quản trị Demo',
            'admin@example.test', v_hash,
            'PREFER_NOT_TO_SAY', 'ACTIVE',
            '2025-01-01T08:00:00Z'
        ),
        (
            'demo_an', 'Nguyễn An',
            'an@example.test', v_hash,
            'MALE', 'ACTIVE',
            '2025-01-02T08:00:00Z'
        ),
        (
            'demo_binh', 'Trần Bình',
            'binh@example.test', v_hash,
            'MALE', 'ACTIVE',
            '2026-01-10T08:00:00Z'
        ),
        (
            'demo_chi', 'Lê Chi',
            'chi@example.test', v_hash,
            'FEMALE', 'ACTIVE',
            '2026-03-01T08:00:00Z'
        ),
        (
            'demo_locked', 'Tài khoản bị khóa',
            'locked@example.test', v_hash,
            'OTHER', 'LOCKED',
            '2026-11-10T08:00:00Z'
        )
    ON CONFLICT (username) DO NOTHING;

    -- Lấy ID thật thay vì giả định An luôn có ID = 2.
    SELECT user_id INTO STRICT v_admin
    FROM users WHERE username = 'demo_admin';

    SELECT user_id INTO STRICT v_an
    FROM users WHERE username = 'demo_an';

    SELECT user_id INTO STRICT v_binh
    FROM users WHERE username = 'demo_binh';

    SELECT user_id INTO STRICT v_chi
    FROM users WHERE username = 'demo_chi';

    SELECT user_id INTO STRICT v_locked
    FROM users WHERE username = 'demo_locked';

    -- 2. Gán quyền hệ thống.
    INSERT INTO user_roles (user_id, role_id)
    SELECT v_admin, role_id
    FROM roles
    WHERE role_code = 'ADMIN'
    ON CONFLICT (user_id, role_id) DO NOTHING;

    INSERT INTO user_roles (user_id, role_id)
    SELECT member_id, r.role_id
    FROM unnest(
        ARRAY[v_an, v_binh, v_chi, v_locked]
    ) AS members(member_id)
    CROSS JOIN roles r
    WHERE r.role_code = 'USER'
    ON CONFLICT (user_id, role_id) DO NOTHING;

    -- 3. Tình bạn được lưu theo cặp ID nhỏ/lớn.
    INSERT INTO friendships (
        user_low_id, user_high_id, created_at
    )
    VALUES
        (
            LEAST(v_an, v_binh), GREATEST(v_an, v_binh),
            '2026-03-02T08:00:00Z'
        ),
        (
            LEAST(v_binh, v_chi), GREATEST(v_binh, v_chi),
            '2026-03-02T08:00:00Z'
        )
    ON CONFLICT (user_low_id, user_high_id) DO NOTHING;

    -- 4. Lời mời An -> Chi.
    INSERT INTO friend_requests (
        sender_id, receiver_id, status, created_at
    )
    SELECT v_an, v_chi, 'PENDING', '2026-11-20T08:00:00Z'
    WHERE NOT EXISTS (
        SELECT 1
        FROM friend_requests
        WHERE sender_id = v_an AND receiver_id = v_chi
    )
    ON CONFLICT DO NOTHING;

    -- 5. Chi block tài khoản demo_locked.
    INSERT INTO user_blocks (blocker_id, blocked_id, created_at)
    VALUES (v_chi, v_locked, '2026-11-21T08:00:00Z')
    ON CONFLICT (blocker_id, blocked_id) DO NOTHING;

    -- 6. Tìm chat riêng đã seed để lần chạy sau dùng lại.
    SELECT conversation_id INTO v_direct
    FROM direct_conversations
    WHERE user_low_id = LEAST(v_an, v_binh)
      AND user_high_id = GREATEST(v_an, v_binh);

    IF v_direct IS NULL THEN
        INSERT INTO conversations (
            conversation_type, created_by, created_at
        )
        VALUES ('DIRECT', v_an, '2026-03-02T09:00:00Z')
        RETURNING conversation_id INTO v_direct;

        INSERT INTO direct_conversations (
            conversation_id, user_low_id, user_high_id
        )
        VALUES (
            v_direct,
            LEAST(v_an, v_binh),
            GREATEST(v_an, v_binh)
        );
    END IF;

    -- 7. Tạo nhóm demo có người tạo và hai thành viên khác.
    SELECT conversation_id INTO v_group
    FROM chat_groups
    WHERE group_name = '[DATA-01] Đồ án Java'
      AND created_by = v_an
    ORDER BY conversation_id
    LIMIT 1;

    IF v_group IS NULL THEN
        INSERT INTO conversations (
            conversation_type, created_by, created_at
        )
        VALUES ('GROUP', v_an, '2026-03-02T10:00:00Z')
        RETURNING conversation_id INTO v_group;

        INSERT INTO chat_groups (
            conversation_id, group_name, created_by, created_at
        )
        VALUES (
            v_group,
            '[DATA-01] Đồ án Java',
            v_an,
            '2026-03-02T10:00:00Z'
        );
    END IF;

    -- 8. Thành viên phải tồn tại trước khi chèn tin nhắn.
    INSERT INTO conversation_members (
        conversation_id, user_id, member_role, joined_at
    )
    VALUES
        (v_direct, v_an, 'MEMBER', '2026-03-02T09:00:00Z'),
        (v_direct, v_binh, 'MEMBER', '2026-03-02T09:00:00Z'),
        (v_group, v_an, 'ADMIN', '2026-03-02T10:00:00Z'),
        (v_group, v_binh, 'MEMBER', '2026-03-02T10:00:00Z'),
        (v_group, v_chi, 'MEMBER', '2026-03-02T10:00:00Z')
    ON CONFLICT (conversation_id, user_id) DO NOTHING;

    -- 9. Tin nhắn rõ. Các trường mã hóa nhận NULL.
    INSERT INTO messages (
        conversation_id, sender_id, body_text, created_at
    )
    SELECT
        sample.conversation_id,
        sample.sender_id,
        sample.body_text,
        sample.created_at
    FROM (
        VALUES
            (
                v_direct, v_an,
                '[DATA-01] Mai họp lúc 8h nhé.',
                TIMESTAMPTZ '2026-11-22T08:00:00Z'
            ),
            (
                v_direct, v_binh,
                '[DATA-01] Nội dung quảng cáo gây phiền.',
                TIMESTAMPTZ '2026-11-22T08:01:00Z'
            ),
            (
                v_group, v_an,
                '[DATA-01] Nhóm mình kiểm tra database.',
                TIMESTAMPTZ '2026-11-22T09:00:00Z'
            ),
            (
                v_group, v_chi,
                '[DATA-01] Mình đã đọc yêu cầu.',
                TIMESTAMPTZ '2026-11-22T09:01:00Z'
            )
    ) AS sample(conversation_id, sender_id, body_text, created_at)
    WHERE NOT EXISTS (
        SELECT 1 FROM messages m
        WHERE m.conversation_id = sample.conversation_id
          AND m.sender_id = sample.sender_id
          AND m.body_text = sample.body_text
          AND m.created_at = sample.created_at
    );

    SELECT message_id INTO STRICT v_spam_message
    FROM messages
    WHERE conversation_id = v_direct
      AND sender_id = v_binh
      AND body_text = '[DATA-01] Nội dung quảng cáo gây phiền.'
      AND created_at = '2026-11-22T08:01:00Z';

    -- 10. An báo cáo tin do Bình gửi trong cùng cuộc chat.
    INSERT INTO spam_reports (
        reporter_id, reported_user_id, message_id,
        reason, status, created_at
    )
    SELECT
        v_an, v_binh, v_spam_message,
        'SPAM', 'OPEN', '2026-11-22T08:02:00Z'
    WHERE NOT EXISTS (
        SELECT 1 FROM spam_reports
        WHERE reporter_id = v_an
          AND message_id = v_spam_message
          AND reason = 'SPAM'
    );

    -- 11. Minh họa xóa một tin và xóa lịch sử riêng.
    INSERT INTO message_hidden_for (message_id, user_id, hidden_at)
    VALUES (v_spam_message, v_binh, '2026-11-22T08:03:00Z')
    ON CONFLICT (message_id, user_id) DO NOTHING;

    INSERT INTO conversation_clear_markers (
        conversation_id, user_id, cleared_at
    )
    VALUES (v_group, v_chi, '2026-11-22T08:59:00Z')
    ON CONFLICT (conversation_id, user_id) DO NOTHING;

    -- 12. An có một phiên lịch sử vào ngày 15 mỗi tháng,
    -- từ 2025 đến tháng 11/2026. Mỗi phiên đã kết thúc.
    -- UUID cố định theo tháng giúp chạy lại không tạo thêm phiên.
    INSERT INTO user_sessions (
        session_id, user_id, started_at, last_seen_at,
        ended_at, device_info
    )
    SELECT
        md5('DATA-01-an-' || to_char(month_start, 'YYYY-MM'))::uuid,
        v_an,
        month_start + INTERVAL '14 days 8 hours',
        month_start + INTERVAL '14 days 8 hours 20 minutes',
        month_start + INTERVAL '14 days 8 hours 30 minutes',
        '[DATA-01] Máy demo'
    FROM generate_series(
        TIMESTAMPTZ '2025-01-01T00:00:00Z',
        TIMESTAMPTZ '2026-11-01T00:00:00Z',
        INTERVAL '1 month'
    ) AS months(month_start)
    ON CONFLICT (session_id) DO NOTHING;

    -- 13. Nhật ký đăng nhập tương ứng các phiên demo.
    INSERT INTO login_history (
        user_id, username_snapshot, full_name_snapshot,
        login_status, occurred_at
    )
    SELECT
        v_an, 'demo_an', 'Nguyễn An', 'SUCCESS', s.started_at
    FROM user_sessions s
    WHERE s.user_id = v_an
      AND s.device_info = '[DATA-01] Máy demo'
      AND NOT EXISTS (
          SELECT 1 FROM login_history h
          WHERE h.user_id = v_an
            AND h.occurred_at = s.started_at
            AND h.login_status = 'SUCCESS'
      );

    -- Public demo key material, generated with Java RSA-3072/OAEP-SHA256.
    -- Matching PRIVATE keys exist only in src/test/resources/data01/ for tests.
    -- These published demo keys must never protect real user messages.
    IF EXISTS (SELECT 1 FROM users WHERE username = 'demo_an'
        AND public_key IS NOT NULL AND public_key <> decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA0wzk9oFHIvLfj0xZ8PTPvMXyYQkOzInTqr2NnXfX6l/XFMWFswFVeJq5xPYFPI6FA1PEmUycXtdK/hFPLXH1LvFRq6Ma4H79IVs/mxALJAmCmi9n0jjrzkpQAheFzt8y2kstoThjQzgUrBKnOgOWrzibDgPI7f97JhnhaUdW7fEdliSGQ2FqcNTlemX1xWZtw1wq6Jc0CyQWXqrcT8Y9lKSSWzD1X92+nc5TZYzBHPxkctAXvfPI/aXxiw4xq2xYmlu4sAp0Kkw9VL+lxkjU4wCu7BB5xMjBb5JDYDlP6SsHnCvkCkZHT+RZlfevdxTWjvK3ks92uFrDYrycta/8AU/H0gHgGovnAMM6CP9typgupgvAnzX20czCHsLgFkIzYwmU+omKx9HaHHrA2tYF7GwoV2AnanRpgGWiklvcU1t7IOEsq9v+ALfFLWBibvYYpUQ91Jp5EFzgLQwMmJChZrlCAS9UQN8mNvBB2bKaXWrL89RWqfTz8pmZJdLD0AotAgMBAAE=', 'base64')) THEN
        RAISE EXCEPTION 'DATA-01: demo_an already has a different public key; use an isolated demo DB';
    END IF;
    UPDATE users SET public_key = decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA0wzk9oFHIvLfj0xZ8PTPvMXyYQkOzInTqr2NnXfX6l/XFMWFswFVeJq5xPYFPI6FA1PEmUycXtdK/hFPLXH1LvFRq6Ma4H79IVs/mxALJAmCmi9n0jjrzkpQAheFzt8y2kstoThjQzgUrBKnOgOWrzibDgPI7f97JhnhaUdW7fEdliSGQ2FqcNTlemX1xWZtw1wq6Jc0CyQWXqrcT8Y9lKSSWzD1X92+nc5TZYzBHPxkctAXvfPI/aXxiw4xq2xYmlu4sAp0Kkw9VL+lxkjU4wCu7BB5xMjBb5JDYDlP6SsHnCvkCkZHT+RZlfevdxTWjvK3ks92uFrDYrycta/8AU/H0gHgGovnAMM6CP9typgupgvAnzX20czCHsLgFkIzYwmU+omKx9HaHHrA2tYF7GwoV2AnanRpgGWiklvcU1t7IOEsq9v+ALfFLWBibvYYpUQ91Jp5EFzgLQwMmJChZrlCAS9UQN8mNvBB2bKaXWrL89RWqfTz8pmZJdLD0AotAgMBAAE=', 'base64'), public_key_algorithm = 'RSA'
    WHERE username = 'demo_an' AND public_key IS NULL;
    IF EXISTS (SELECT 1 FROM users WHERE username = 'demo_binh'
        AND public_key IS NOT NULL AND public_key <> decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA46AtxRJRjoxkIAs6yEJwcGxcly9pPIeqsAT3hKffTQVJqR0WYeh6Aj0JKZ48W9Wj8LxPBKWhg4htNlc3J4X2mZU9HDguaFRIrAgdA+jGmVEnCwfI1XtNB4I0s/qSbeZMopKFP6FaPEaCfeaX1nIVgj5lbcby017LxasIwOhYCa9hGL6MiRPj5d5sf9aUojw3CssXaFibcT69v1yTkpQqpOQXwdq4nmEBarDB9MPRqdrpnKgMgPFSCxj3a7RYV67elKN/oiek1ocq7ixanWhwIY4T7nZ5+GN5CH0svmq9LwbX24wtj2/6dNcOELpko3j3iq5Gp6gRmAOlT/RkVGQ6oiYmoFN152OtgIF12vgFgvu+/yGo4SPjqdb6hOn9mQR+iZ4W9lvcg42AJYDbQf+Om9IwCk0ZgEBpdVRVMW1XLfiy/D9zE7y28TH4ttfKaMA1dZ2Sjrh2iNwafl+lRdcZc6m6l0tCa8z4MolBgLMPZJkWh54qIp9xz3s3VDslKdu3AgMBAAE=', 'base64')) THEN
        RAISE EXCEPTION 'DATA-01: demo_binh already has a different public key; use an isolated demo DB';
    END IF;
    UPDATE users SET public_key = decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA46AtxRJRjoxkIAs6yEJwcGxcly9pPIeqsAT3hKffTQVJqR0WYeh6Aj0JKZ48W9Wj8LxPBKWhg4htNlc3J4X2mZU9HDguaFRIrAgdA+jGmVEnCwfI1XtNB4I0s/qSbeZMopKFP6FaPEaCfeaX1nIVgj5lbcby017LxasIwOhYCa9hGL6MiRPj5d5sf9aUojw3CssXaFibcT69v1yTkpQqpOQXwdq4nmEBarDB9MPRqdrpnKgMgPFSCxj3a7RYV67elKN/oiek1ocq7ixanWhwIY4T7nZ5+GN5CH0svmq9LwbX24wtj2/6dNcOELpko3j3iq5Gp6gRmAOlT/RkVGQ6oiYmoFN152OtgIF12vgFgvu+/yGo4SPjqdb6hOn9mQR+iZ4W9lvcg42AJYDbQf+Om9IwCk0ZgEBpdVRVMW1XLfiy/D9zE7y28TH4ttfKaMA1dZ2Sjrh2iNwafl+lRdcZc6m6l0tCa8z4MolBgLMPZJkWh54qIp9xz3s3VDslKdu3AgMBAAE=', 'base64'), public_key_algorithm = 'RSA'
    WHERE username = 'demo_binh' AND public_key IS NULL;
    IF EXISTS (SELECT 1 FROM users WHERE username = 'demo_chi'
        AND public_key IS NOT NULL AND public_key <> decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA5+4DXbP675mwLrNrpuYSTVN1HUU3xEL7tvQuhBa8McYOw2OQ0fpNHkO71EByn2P89ozIpRQ6umV1MAOXYfFlPYp1YiPuf3O9kzZP8Cf3zT4oAc7gmVWoa7at1oGLYRSnnNuIHePn826+/nc/I8oTrQDWe1FCn8J7Qu7QgamQhqE/PZGxwWWlr3Bf5l5s+R9zb0bzkebm6Rya1fbNoR/al3oQ8wTXWe7kgi3dfgfTxJpREa6kbLONSjhwk1Vantk2jX+EZeC/H+BUxS01XL6eSpFvtL0fFY984o0wwyGJbRbKXKKLDE8cHq3h0KOtn449g4SokyjAhb1jQe1cQMyzeC4eIi3Ak0hiFw0S2Gqmxbj87qJvNWppqFBLy5wpr92jni0ILsx/bl20nfvgrg+pYKBKAmjM1QM+3vQvu9r2tKjmi7N4+8hg52/JfxUellFlp5BYfBqTGqEcwpRLNOOuHhON0rZfBR5nOC8TdcyxY2z2clJy8eXBol7MLBR58f+5AgMBAAE=', 'base64')) THEN
        RAISE EXCEPTION 'DATA-01: demo_chi already has a different public key; use an isolated demo DB';
    END IF;
    UPDATE users SET public_key = decode('MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA5+4DXbP675mwLrNrpuYSTVN1HUU3xEL7tvQuhBa8McYOw2OQ0fpNHkO71EByn2P89ozIpRQ6umV1MAOXYfFlPYp1YiPuf3O9kzZP8Cf3zT4oAc7gmVWoa7at1oGLYRSnnNuIHePn826+/nc/I8oTrQDWe1FCn8J7Qu7QgamQhqE/PZGxwWWlr3Bf5l5s+R9zb0bzkebm6Rya1fbNoR/al3oQ8wTXWe7kgi3dfgfTxJpREa6kbLONSjhwk1Vantk2jX+EZeC/H+BUxS01XL6eSpFvtL0fFY984o0wwyGJbRbKXKKLDE8cHq3h0KOtn449g4SokyjAhb1jQe1cQMyzeC4eIi3Ak0hiFw0S2Gqmxbj87qJvNWppqFBLy5wpr92jni0ILsx/bl20nfvgrg+pYKBKAmjM1QM+3vQvu9r2tKjmi7N4+8hg52/JfxUellFlp5BYfBqTGqEcwpRLNOOuHhON0rZfBR5nOC8TdcyxY2z2clJy8eXBol7MLBR58f+5AgMBAAE=', 'base64'), public_key_algorithm = 'RSA'
    WHERE username = 'demo_chi' AND public_key IS NULL;

    SELECT conversation_id INTO v_crypto FROM chat_groups
    WHERE group_name = '[DATA-01] Encrypted demo' AND created_by = v_an;
    IF v_crypto IS NULL THEN
        INSERT INTO conversations (conversation_type, created_by, created_at)
        VALUES ('GROUP', v_an, '2026-11-22T10:00:00Z')
        RETURNING conversation_id INTO v_crypto;
        INSERT INTO chat_groups (conversation_id, group_name, created_by,
            encryption_enabled, current_key_version, created_at)
        VALUES (v_crypto, '[DATA-01] Encrypted demo', v_an, TRUE, 2,
            '2026-11-22T10:00:00Z');
    END IF;
    INSERT INTO conversation_members (conversation_id, user_id, member_role, joined_at, left_at)
    VALUES
        (v_crypto, v_an, 'ADMIN', '2026-11-22T10:00:00Z', NULL),
        (v_crypto, v_binh, 'MEMBER', '2026-11-22T10:00:00Z', NULL),
        (v_crypto, v_chi, 'MEMBER', '2026-11-22T10:00:00Z', '2026-11-23T10:00:00Z')
    ON CONFLICT (conversation_id, user_id) DO NOTHING;
    INSERT INTO conversation_key_envelopes
        (conversation_id, user_id, key_version, key_algorithm, encrypted_key, created_at)
    VALUES (v_crypto, v_an, 1, 'RSA-OAEP-SHA256-MGF1-SHA256',
        decode('qsxuxussma3tM4KMKfvzOUDdIDqCzLpknbqj3hL5Qr1AL7fbs2YJK8mkwDqjwjR63d6BTUlWVmRQqpYOwl03kcaQHer4V0ddGBWNgD+mxmmQFO5i1szI+ujmNGgMpnF/CFldJaTctKLpOZstMHtajeeKENAdj+oVfG6TutvZmnOun0AhIxglMsc5h94slD3xqkT1yQl396VSjCzeBMWrgGeoSxJYZjPcRjmFQciEju4E94pd75iCd9qFfzgbQq4d/wqpufAfNaZ+2G8qs12EKqCgp3s2f5YnFeEAWALZswroDJevhL41k/5Ew0uCRg4FRzYBoiAxzUBxbZAn4rJsZvVRwquzZbhOpjaHZJoa+yKEtAlgOpf9nlflVHjp/0CU62zXV/cNmEP7Ku+OZe8IpU9qOGBWi+zjWChc8LzePk0jszg1K2mEJ+SKa8RN08QJjjZP8eSCUnW4K7bkNGM3AERElj6CgOIp4/IHlSDESPT6ptLi2d13y6O9bG4gZECm', 'base64'),
        '2026-11-22T10:00:00Z')
    ON CONFLICT (conversation_id, user_id, key_version) DO NOTHING;
    INSERT INTO conversation_key_envelopes
        (conversation_id, user_id, key_version, key_algorithm, encrypted_key, created_at)
    VALUES (v_crypto, v_binh, 1, 'RSA-OAEP-SHA256-MGF1-SHA256',
        decode('nbTRZiLjiCgAczpbjW/cQUefZbicvOtG7Icw1HwZglxQ9nXJvWys73xH4OmTDx4oU4qSF7fNdjO317wWu3Dr/uTySfZ3Js2jVcftMxl3rhkE8ouWuTnFhiw9hGnAAQiaEHH2bmKTKxNrmTBpKO0NZoRxeirx60azKH9fWf06LaiI7bFqp76AnZCwkxwhUHO+8xDxdmb2cWvBWXOgMwO28sqknolMxuOWv6p+jtgsX2OJ+Chm6rG+xiZoYNenshhWjD4GBupm9oojEn53TH9FFP+lt7nDahAwUAzdG1Q+yFREGsIrL8WU7gkx8giK4bBiHCXDSrkcrta5aoqEvp3thm1l6kKUXwtWenmxqJjkDCfInBTm+U73poeFGYzgyrkcn6z68cqXK6jz0OAty+X7zVTLkTpYz5zQopKyaqYnIQVLek1zhIzdqTI/B3zMhBNsMLu08eGZ8zstOTjMx45iklEz2rQhuaHn9XgWJS7QcfASBkWtmXPYdsRR8cegddL2', 'base64'),
        '2026-11-22T10:00:00Z')
    ON CONFLICT (conversation_id, user_id, key_version) DO NOTHING;
    INSERT INTO conversation_key_envelopes
        (conversation_id, user_id, key_version, key_algorithm, encrypted_key, created_at)
    VALUES (v_crypto, v_chi, 1, 'RSA-OAEP-SHA256-MGF1-SHA256',
        decode('QrfB53Wt8iK9tVW7nA8WOtQiuFNn0hwj9+eCuLL8lLEqCCU9yUXoQaNtZVL/deWuPSQfdLo8w1p99MuiniwTLSUaurhzK2gIFYigaNCQtcXwF8tP9Rc40GDcnMS8lW9v383UshcLyJejgK+Taz/kFTraVpGE68VtBpdVsI2QwLiRv2ueHn87evDPpPodgYx5/MRQc5r+065U24ai6rK9z6Lf11GOSZ28fvEnuIOioZckhk8rSexPcSO9mIItNW2K0nm+N01S+UnLR9F3IQ55ZNrxUb9VYC9EzR2OicPTcU78udrcPGp7d+GkCkhxQbLqdSmUiQdp+21F8Ysm+eYNDlqmjnvV5OGnmFJq4es5RnLVWkPo23whDMoYnWttgxTszQ7phHyRuZq3RMCPamD1wHD8eAJ8B/YRXoDHKXRyNT40HkKuIPqewlm2hT/dIs9fVGMuqp1BuGs0CmNzh/4AodVLIcPBJ7QIEfWtPrm/O8lJ+PP9T0VeY/brwu4+XdtB', 'base64'),
        '2026-11-22T10:00:00Z')
    ON CONFLICT (conversation_id, user_id, key_version) DO NOTHING;
    INSERT INTO messages
        (conversation_id, sender_id, ciphertext, nonce, encryption_algorithm, key_version, created_at)
    SELECT v_crypto, v_an,
        decode('9fQk32jg9i7tPweToxPiLLovJT+fqBAeyN/ZoQjw6A+PPIA=', 'base64'),
        decode('gwXJZcFk2TAspFFQ', 'base64'),
        'AES-256-GCM', 1, '2026-11-22T10:01:00Z'
    WHERE NOT EXISTS (SELECT 1 FROM messages WHERE conversation_id = v_crypto
        AND sender_id = v_an AND key_version = 1
        AND created_at = '2026-11-22T10:01:00Z');
    INSERT INTO conversation_key_envelopes
        (conversation_id, user_id, key_version, key_algorithm, encrypted_key, created_at)
    VALUES (v_crypto, v_an, 2, 'RSA-OAEP-SHA256-MGF1-SHA256',
        decode('LHsLSQmNy8estRlVrp3yB+rk0vONplUsGHUqoQG9sh58B91MLAMbKBiumXjBhcOyQYMDBi+MbbiqmLc1faU+x04dMq+yxVeoFwLSlhZJoIlh7TLdizuzsWiY/QCQqEezZBdjz+oFEV2guJ2Lud1kn2R3ja0Eiu4P0ZySIVrFV3yqHGCzxXGzIynOxgg3OK76dkiAwBR4PpmqeXlsGvtsAhUu/lzqEizu1GZVgCpWXv8HhAfKPkc6INQew1ggW8rwZ7NWcZYMerSApUqmib2IAd1cIS7/zin3RPAqC5t7izhsmp0BDOnh4eAw49uHtWHYPNHS2L/m+MyatJUrAnGueZSyONsmf65Rp+KsfnF22LMBD2Euk8iup7tYU7qqs+KONA15Iio+lXsjk6CH/fcTMqUlKophzfAVltlhvohPJqtJrORosyhhBVYk1yUegkZYQOGx68tTtX4BNe0H4GBSJ5tT8ymBlarFYj9NmGc14Jtq3uW0NCK1mEtZkh30Z4eM', 'base64'),
        '2026-11-23T10:00:00Z')
    ON CONFLICT (conversation_id, user_id, key_version) DO NOTHING;
    INSERT INTO conversation_key_envelopes
        (conversation_id, user_id, key_version, key_algorithm, encrypted_key, created_at)
    VALUES (v_crypto, v_binh, 2, 'RSA-OAEP-SHA256-MGF1-SHA256',
        decode('gjQFtUxJTHNzvVKQm8Y+mTWp6pZzoChVQJS5YhGixYTPRz6m2ecinVG8f25c+ZqscAkV5nmLKWaTWb8TMcNipka6NeiUhQGBHg5JPBAZz1b+b0Bej3K3YZypHC1g+KSrQhrjBCLzXqDjsvmEBv/2BF+D9EcAV0EYu4seDBvDADnt8WqXJcyllcX859Lq6NLqse8dN0J9dGOAN9hMv0Z6MmAjMxQNwhUcRgCrZvDQu8ACsufgWdBgNiqCb00hhiH+yTDpcIcvab2Bl4WFSbknyZEWPOhwhQMb++yugIetKyVYwYMIscx9P17OygwODKUqbGFnuRuxJZ0HkcsLHkdjF8/2ogiLWFM1f37FmnfNcrJf+9RIcPWzZWd4nXPNKQXWLthcBIZvatxGCYVAnw/crpmV8eXvBuiwsjE7Ka7bSX60Z2JZLR5V9y9C0GC+Q2wvdPL9f2q+40xdRkDUmNQThd2BpIKQMx9tZKPwL4pd4uOuxXwARtt/eomxgNE+iKKe', 'base64'),
        '2026-11-23T10:00:00Z')
    ON CONFLICT (conversation_id, user_id, key_version) DO NOTHING;
    INSERT INTO messages
        (conversation_id, sender_id, ciphertext, nonce, encryption_algorithm, key_version, created_at)
    SELECT v_crypto, v_an,
        decode('aCthd5zdDyUBMjrXkV8IH/kmfcqALzqYToj39NWfYmD8Kzc=', 'base64'),
        decode('hDFBgKmtUEsPIqtW', 'base64'),
        'AES-256-GCM', 2, '2026-11-23T10:01:00Z'
    WHERE NOT EXISTS (SELECT 1 FROM messages WHERE conversation_id = v_crypto
        AND sender_id = v_an AND key_version = 2
        AND created_at = '2026-11-23T10:01:00Z');

    -- One used and one expired reset token; only SHA-256 digests are stored.
    INSERT INTO password_reset_tokens (user_id, token_hash, created_at, expires_at, used_at)
    VALUES
        (v_an, encode(digest('DATA-01-used-reset-token', 'sha256'), 'hex'),
            '2026-11-20T08:00:00Z', '2026-11-20T09:00:00Z', '2026-11-20T08:10:00Z'),
        (v_binh, encode(digest('DATA-01-expired-reset-token', 'sha256'), 'hex'),
            '2026-11-20T08:00:00Z', '2026-11-20T09:00:00Z', NULL)
    ON CONFLICT (token_hash) DO NOTHING;

    INSERT INTO llm_usage_logs (user_id, conversation_id, source_message_id, feature,
        provider, model_name, input_tokens, output_tokens, status, created_at)
    SELECT v_an, v_direct, v_spam_message, 'SUGGEST_REPLY',
        'DATA-01-demo', 'fixture', 10, 5, 'SUCCESS', '2026-11-22T08:02:00Z'
    WHERE NOT EXISTS (SELECT 1 FROM llm_usage_logs WHERE user_id = v_an
        AND provider = 'DATA-01-demo' AND created_at = '2026-11-22T08:02:00Z');

END;
$seed$;

COMMIT;