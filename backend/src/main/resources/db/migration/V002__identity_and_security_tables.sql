-- V002: store, users, RBAC reference data, MFA, sessions, login attempts.
-- Conventions: UUID PKs, store_id on every business row, composite (store_id,id) FKs so a child row
-- can never reference a parent in another store.

CREATE TABLE stores (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slug          text NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,48}[a-z0-9]$'),
    display_name  text NOT NULL CHECK (length(display_name) BETWEEN 1 AND 200),
    legal_name    text,
    timezone      text NOT NULL DEFAULT 'Asia/Kolkata',
    currency      char(3) NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    active        boolean NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE stores IS 'Tenant registry. Not RLS-protected: holds only non-sensitive identity of the shop; needed to resolve the tenant before a store context exists. App role is SELECT-only.';

-- Global reference data (changed only through reviewed migrations, never by the app).
CREATE TABLE roles (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code         text NOT NULL UNIQUE CHECK (code ~ '^[A-Z_]{3,40}$'),
    description  text NOT NULL,
    mfa_required boolean NOT NULL DEFAULT false
);
CREATE TABLE permissions (
    code         text PRIMARY KEY CHECK (code ~ '^[A-Z_]{3,60}$'),
    description  text NOT NULL
);
CREATE TABLE role_permissions (
    role_id         uuid NOT NULL REFERENCES roles(id),
    permission_code text NOT NULL REFERENCES permissions(code),
    PRIMARY KEY (role_id, permission_code)
);

CREATE TABLE users (
    id                    uuid PRIMARY KEY,
    store_id              uuid NOT NULL REFERENCES stores(id),
    email                 text NOT NULL CHECK (email = lower(email) AND length(email) <= 254),
    display_name          text NOT NULL CHECK (length(display_name) BETWEEN 1 AND 120),
    password_hash         text NOT NULL,
    status                text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
    must_change_password  boolean NOT NULL DEFAULT false,
    password_changed_at   timestamptz,
    last_login_at         timestamptz,
    version               bigint NOT NULL DEFAULT 0,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, email),
    UNIQUE (store_id, id)
);
CREATE TRIGGER users_touch BEFORE UPDATE ON users FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE user_roles (
    store_id   uuid NOT NULL,
    user_id    uuid NOT NULL,
    role_id    uuid NOT NULL REFERENCES roles(id),
    granted_by uuid,
    granted_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, role_id),
    FOREIGN KEY (store_id, user_id) REFERENCES users(store_id, id)
);
CREATE INDEX user_roles_store_user ON user_roles(store_id, user_id);

CREATE TABLE user_mfa (
    user_id        uuid PRIMARY KEY,
    store_id       uuid NOT NULL,
    secret_enc     text NOT NULL,          -- AES-256-GCM envelope, never plaintext
    confirmed_at   timestamptz,            -- NULL until the user proves possession of the device
    last_used_step bigint NOT NULL DEFAULT 0, -- TOTP replay protection
    created_at     timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, user_id) REFERENCES users(store_id, id)
);

CREATE TABLE user_recovery_codes (
    id         uuid PRIMARY KEY,
    store_id   uuid NOT NULL,
    user_id    uuid NOT NULL,
    code_hash  bytea NOT NULL,             -- SHA-256 of a 50+ bit random code; shown once
    used_at    timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, user_id) REFERENCES users(store_id, id),
    UNIQUE (user_id, code_hash)
);

CREATE TABLE admin_sessions (
    id               uuid PRIMARY KEY,
    store_id         uuid NOT NULL,
    user_id          uuid NOT NULL,
    token_hash       bytea NOT NULL UNIQUE,   -- SHA-256 of the opaque cookie secret
    state            text NOT NULL CHECK (state IN ('PENDING_PASSWORD_CHANGE','PENDING_MFA_ENROLL','PENDING_MFA_VERIFY','ACTIVE')),
    created_at       timestamptz NOT NULL DEFAULT now(),
    last_seen_at     timestamptz NOT NULL DEFAULT now(),
    expires_at       timestamptz NOT NULL,    -- absolute lifetime
    mfa_verified_at  timestamptz,
    mfa_failures     int NOT NULL DEFAULT 0,
    revoked_at       timestamptz,
    revoked_reason   text,
    ip               text,
    user_agent       text,
    FOREIGN KEY (store_id, user_id) REFERENCES users(store_id, id)
);
CREATE INDEX admin_sessions_user ON admin_sessions(store_id, user_id) WHERE revoked_at IS NULL;

CREATE TABLE login_attempts (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    store_id    uuid NOT NULL REFERENCES stores(id),
    email_hash  bytea NOT NULL,              -- HMAC of the lower-cased email; no plaintext for unknown accounts
    ip          text,
    outcome     text NOT NULL CHECK (outcome IN ('SUCCESS','BAD_CREDENTIALS','MFA_BAD_CODE','THROTTLED')),
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX login_attempts_email ON login_attempts(store_id, email_hash, created_at DESC);
CREATE INDEX login_attempts_ip    ON login_attempts(store_id, ip, created_at DESC);
