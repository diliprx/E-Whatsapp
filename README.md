# FreshMart Commerce — WhatsApp-first grocery platform

Modular-monolith (Spring Boot 4 / Java 26 / PostgreSQL+pgvector / Redis) for an independent Indian grocery shop.
Design docs: `docs/` (start with `docs/IMPLEMENTATION_STATUS.md`). **Current state: Phase 1 (foundation) — no customer-facing features yet.**

## Prerequisites
JDK 26 (Temurin) with `JAVA_HOME` pointing at it (the build enforces Java 26), Docker Desktop with Compose. Maven is provided by `backend/mvnw` (pinned, checksum-verified).

## Local development
```powershell
./scripts/init-dev-env.ps1          # creates .env with RANDOM dev secrets (gitignored); never commit it
docker compose up -d                # PostgreSQL (pgvector) + Redis, bound to 127.0.0.1 only
cd backend
./mvnw spring-boot:run "-Dspring-boot.run.profiles=dev" "-Dspring-boot.run.jvmArguments=-Duser.timezone=UTC"
```
First owner: set `BOOTSTRAP_OWNER_EMAIL` and `BOOTSTRAP_OWNER_PASSWORD` in `.env` for **one** start (store must have no users), then blank them.
The owner must change the password and enrol an authenticator app (TOTP) at first login.

## Tests
```powershell
cd backend; ./mvnw verify           # unit + ArchUnit + integration (Testcontainers: real PostgreSQL/pgvector + Redis)
```
Integration tests start their own containers with random credentials and run the same role bootstrap script as docker-compose
(`infrastructure/docker/postgres/initdb/01-roles.sh`), so they exercise the real least-privilege roles.

## Database roles
| Role | Purpose | Notes |
|---|---|---|
| `freshmart_migrator` | owns schema, runs Flyway | NOSUPERUSER, NOBYPASSRLS |
| `freshmart_app` | runtime | DML only on explicitly granted tables, NOBYPASSRLS, owns nothing, RLS always applies |

Every transaction binds the tenant with `set_config('app.store_id', …, true)`; with no context, Row-Level Security returns nothing.

## Security
See `SECURITY.md` for vulnerability reporting. No claim of absolute security is made.
