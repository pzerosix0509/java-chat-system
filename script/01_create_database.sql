-- Run against postgres as a role allowed to CREATE DATABASE.
-- Defaults match release/server.example.properties. Override with psql -v.
\set ON_ERROR_STOP on
\if :{?db_name}
\else
  \set db_name chat_app_db
\endif
\if :{?db_owner}
\else
  \set db_owner chat_app
\endif
CREATE DATABASE :"db_name" OWNER :"db_owner" ENCODING 'UTF8' TEMPLATE template0;
