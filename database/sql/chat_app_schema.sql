-- PostgreSQL entrypoint (psql), không phải MySQL CLI.
-- Chạy từ thư mục bất kỳ:
--   psql -h localhost -U chat_app -d chat_app_db -f chat_app_schema.sql
-- Các file số thứ tự là schema chuẩn; \ir resolves include theo đường dẫn
-- của file này nên không phụ thuộc thư mục hiện tại.
\set ON_ERROR_STOP on
\ir schema/00_database.sql
\ir schema/10_users_auth.sql
\ir schema/20_social.sql
\ir schema/30_conversations.sql
\ir schema/40_messages.sql
\ir schema/50_reports_and_llm.sql
\ir schema/60_views.sql
