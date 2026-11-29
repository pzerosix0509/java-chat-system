-- Connect to an existing empty application database. Paths resolve from this file.
\set ON_ERROR_STOP on
\ir 02_create_tables.sql
\ir 03_add_constraints.sql
\ir 05_views_and_reports.sql
\ir 04_sample_data.sql
