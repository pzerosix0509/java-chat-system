-- DATA-01: nâng cấp schema PostgreSQL cũ sang các ràng buộc tài khoản/chat mới.
-- Chạy bằng tài khoản sở hữu bảng, từ thư mục gốc repo:
-- psql -U chat_app -d chat_app_db -v ON_ERROR_STOP=1 -f database/sql/migrations/002_update_auth_and_conversation_constraints.sql
-- Schema nguồn là database/sql/schema/. DB mới dùng schema mới nhất.
-- Migration 001 chỉ cần chạy trước nếu DB còn thiếu các cột ngữ cảnh LLM.
-- Chạy khi server ứng dụng đã dừng vì migration khóa các bảng liên quan.
-- Mọi thay đổi nằm trong một transaction; lỗi sẽ rollback khi psql thoát.
-- Có thể chạy lại trên schema cũ, schema hiện tại hoặc sau lần chạy thành công.
-- Khi dữ liệu vi phạm, xử lý theo thông báo rồi chạy lại; script giữ nguyên dữ liệu.

\set ON_ERROR_STOP on

BEGIN;
SET LOCAL lock_timeout = '10s';

-- Ngăn ghi đồng thời trong khoảng kiểm tra dữ liệu và thay ràng buộc.
-- Nếu chưa có các bảng này, hãy tạo DB từ schema thay vì chạy migration.
LOCK TABLE public.users, public.conversations, public.direct_conversations,
    public.chat_groups, public.conversation_key_envelopes, public.messages
    IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM public.direct_conversations d
        LEFT JOIN public.conversations c USING (conversation_id)
        WHERE c.conversation_type IS DISTINCT FROM 'DIRECT'
    ) THEN
        RAISE EXCEPTION 'Migration 002: direct_conversations có hội thoại cha bị thiếu hoặc sai loại. Kiểm tra conversation_id trước khi chạy lại.';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM public.chat_groups g
        LEFT JOIN public.conversations c USING (conversation_id)
        WHERE c.conversation_type IS DISTINCT FROM 'GROUP'
    ) THEN
        RAISE EXCEPTION 'Migration 002: chat_groups có hội thoại cha bị thiếu hoặc sai loại. Kiểm tra conversation_id trước khi chạy lại.';
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.conversation_key_envelopes
        WHERE key_version IS NULL OR key_version <= 0
    ) THEN
        RAISE EXCEPTION 'Migration 002: envelope có key_version NULL, bằng 0 hoặc âm. Kiểm tra conversation_id, user_id, key_version trước khi chạy lại.';
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.messages
        WHERE (
            (body_text IS NOT NULL
                AND ciphertext IS NULL
                AND nonce IS NULL
                AND encryption_algorithm IS NULL
                AND key_version IS NULL)
            OR
            (body_text IS NULL
                AND ciphertext IS NOT NULL
                AND nonce IS NOT NULL
                AND encryption_algorithm IS NOT NULL
                AND key_version IS NOT NULL
                AND key_version > 0)
        ) IS NOT TRUE
    ) THEN
        RAISE EXCEPTION 'Migration 002: messages vi phạm chk_message_content mới. Kiểm tra message_id và các trường mã hóa trước khi chạy lại.';
    END IF;
END;
$$;

-- Tài khoản cũ chưa đăng ký public key được giữ NULL ở cả hai cột.
ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS public_key BYTEA,
    ADD COLUMN IF NOT EXISTS public_key_algorithm VARCHAR(80);

ALTER TABLE public.users
    DROP CONSTRAINT IF EXISTS chk_users_public_key;
ALTER TABLE public.users
    ADD CONSTRAINT chk_users_public_key CHECK (
        (public_key IS NULL AND public_key_algorithm IS NULL)
        OR
        (public_key IS NOT NULL
            AND octet_length(public_key) > 0
            AND public_key_algorithm IS NOT NULL
            AND length(btrim(public_key_algorithm)) > 0)
    );

-- Các dòng cũ nhận loại cố định của bảng khi cột được thêm lần đầu.
ALTER TABLE public.direct_conversations
    ADD COLUMN IF NOT EXISTS conversation_type VARCHAR(10) NOT NULL DEFAULT 'DIRECT';
ALTER TABLE public.chat_groups
    ADD COLUMN IF NOT EXISTS conversation_type VARCHAR(10) NOT NULL DEFAULT 'GROUP';

-- Nếu cột đã được thêm thủ công, chuẩn hóa default và NOT NULL.
-- Giá trị NULL/sai loại có sẵn sẽ làm migration thất bại và rollback.
ALTER TABLE public.direct_conversations
    ALTER COLUMN conversation_type SET DEFAULT 'DIRECT',
    ALTER COLUMN conversation_type SET NOT NULL,
    DROP CONSTRAINT IF EXISTS chk_direct_conversation_type;
ALTER TABLE public.direct_conversations
    ADD CONSTRAINT chk_direct_conversation_type CHECK (conversation_type = 'DIRECT');

ALTER TABLE public.chat_groups
    ALTER COLUMN conversation_type SET DEFAULT 'GROUP',
    ALTER COLUMN conversation_type SET NOT NULL,
    DROP CONSTRAINT IF EXISTS chk_group_conversation_type;
ALTER TABLE public.chat_groups
    ADD CONSTRAINT chk_group_conversation_type CHECK (conversation_type = 'GROUP');

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_constraint
        WHERE conrelid = 'public.conversations'::regclass
            AND conname = 'uq_conversation_id_type'
    ) THEN
        ALTER TABLE public.conversations
            ADD CONSTRAINT uq_conversation_id_type
            UNIQUE (conversation_id, conversation_type);
    END IF;
END;
$$;

-- Thay FK một cột cũ bằng FK ghép. DB đã cập nhật cũng chạy lại được.
ALTER TABLE public.direct_conversations
    DROP CONSTRAINT IF EXISTS fk_direct_conversation;
ALTER TABLE public.direct_conversations
    ADD CONSTRAINT fk_direct_conversation
    FOREIGN KEY (conversation_id, conversation_type)
    REFERENCES public.conversations (conversation_id, conversation_type)
    ON DELETE RESTRICT ON UPDATE RESTRICT;

ALTER TABLE public.chat_groups
    DROP CONSTRAINT IF EXISTS fk_group_conversation;
ALTER TABLE public.chat_groups
    ADD CONSTRAINT fk_group_conversation
    FOREIGN KEY (conversation_id, conversation_type)
    REFERENCES public.conversations (conversation_id, conversation_type)
    ON DELETE RESTRICT ON UPDATE RESTRICT;

ALTER TABLE public.conversation_key_envelopes
    DROP CONSTRAINT IF EXISTS chk_envelope_key_version;
ALTER TABLE public.conversation_key_envelopes
    ADD CONSTRAINT chk_envelope_key_version CHECK (key_version > 0);

ALTER TABLE public.messages
    DROP CONSTRAINT IF EXISTS chk_message_content;
ALTER TABLE public.messages
    ADD CONSTRAINT chk_message_content CHECK (
        (body_text IS NOT NULL
            AND ciphertext IS NULL
            AND nonce IS NULL
            AND encryption_algorithm IS NULL
            AND key_version IS NULL)
        OR
        (body_text IS NULL
            AND ciphertext IS NOT NULL
            AND nonce IS NOT NULL
            AND encryption_algorithm IS NOT NULL
            AND key_version IS NOT NULL
            AND key_version > 0)
    );

COMMIT;
\echo 'Migration 002 completed successfully.'
