-- Migration một lần cho database PostgreSQL được tạo trước khi có các cột ngữ cảnh LLM.
-- Chỉ chạy trên chat_app_db đã có bảng llm_usage_logs; database mới đã có sẵn
-- các cột/khóa ngoại trong schema/50_reports_and_llm.sql.
\set ON_ERROR_STOP on

BEGIN;

ALTER TABLE llm_usage_logs
    ADD COLUMN IF NOT EXISTS conversation_id BIGINT,
    ADD COLUMN IF NOT EXISTS source_message_id BIGINT,
    ADD COLUMN IF NOT EXISTS error_message VARCHAR(500);

CREATE INDEX IF NOT EXISTS idx_llm_conversation
    ON llm_usage_logs(conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_llm_source_message
    ON llm_usage_logs(source_message_id);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_llm_conversation'
        AND conrelid = 'public.llm_usage_logs'::regclass) THEN
        ALTER TABLE llm_usage_logs
            ADD CONSTRAINT fk_llm_conversation FOREIGN KEY (conversation_id)
            REFERENCES conversations(conversation_id) ON DELETE SET NULL ON UPDATE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_llm_source_message'
        AND conrelid = 'public.llm_usage_logs'::regclass) THEN
        ALTER TABLE llm_usage_logs
            ADD CONSTRAINT fk_llm_source_message FOREIGN KEY (source_message_id)
            REFERENCES messages(message_id) ON DELETE SET NULL ON UPDATE RESTRICT;
    END IF;
END $$;

COMMIT;
