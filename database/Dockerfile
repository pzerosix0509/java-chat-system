# PostgreSQL 17 with the project schema imported on first startup.
# Build: docker build -t chatapp-postgres ./database
# Run:   docker run -d --name chatapp-db -p 5432:5432 \
#          -e POSTGRES_PASSWORD='<dev-password>' chatapp-postgres
FROM postgres:17

# Match src/main/resources/config.properties and release/server.example.properties.
ENV POSTGRES_DB=chat_app_db \
    POSTGRES_USER=chat_app

# The official entrypoint runs *.sql here once, when the data directory is empty.
# chat_app_schema.sql includes the numbered files via psql \ir.
COPY sql/ /docker-entrypoint-initdb.d/

HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=10 \
    CMD pg_isready -U "$POSTGRES_USER" -d "$POSTGRES_DB"
