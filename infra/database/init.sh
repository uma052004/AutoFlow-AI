#!/usr/bin/env bash
set -euo pipefail
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv owner_password DB_OWNER_PASSWORD
\getenv app_password DB_APP_PASSWORD
CREATE ROLE autoflow_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE autoflow_app LOGIN PASSWORD :'app_password';
CREATE EXTENSION vector;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO autoflow_owner;
SQL
