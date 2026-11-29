-- Legacy fixture without public-key columns or new subtype columns.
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
    -- từ 2025 đến hiện tại. Mỗi phiên đã kết thúc.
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
END;
$seed$;

COMMIT;