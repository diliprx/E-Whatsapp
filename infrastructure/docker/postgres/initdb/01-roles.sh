#!/bin/bash
# Runs once on first container start, as the bootstrap superuser. Creates the two least-privilege
# application roles. Passwords come from container env, never from files in git.
#   freshmart_migrator : owns the schema, runs Flyway. Not superuser, NOBYPASSRLS.
#   freshmart_app      : runtime role. DML only on explicitly granted tables, NOBYPASSRLS,
#                        not an owner, so Row-Level Security always applies to it.
set -euo pipefail
: "${DB_MIGRATOR_PASSWORD:?}" "${DB_APP_PASSWORD:?}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v migrator_pw="$DB_MIGRATOR_PASSWORD" -v app_pw="$DB_APP_PASSWORD" -v dbname="$POSTGRES_DB" <<'SQL'
CREATE ROLE freshmart_migrator LOGIN PASSWORD :'migrator_pw'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
CREATE ROLE freshmart_app LOGIN PASSWORD :'app_pw'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

REVOKE ALL ON DATABASE :"dbname" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"dbname" TO freshmart_migrator, freshmart_app;

-- Extensions are created by the superuser (pgvector is not "trusted").
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS citext;

ALTER SCHEMA public OWNER TO freshmart_migrator;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO freshmart_app;

ALTER ROLE freshmart_app SET statement_timeout = '30s';
ALTER ROLE freshmart_app SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE freshmart_app SET lock_timeout = '10s';
SQL
