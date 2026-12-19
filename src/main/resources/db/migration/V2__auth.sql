-- Step 10a: local users, logins and the audit log.

CREATE TABLE app_user (
    id                   TEXT PRIMARY KEY,
    username             TEXT NOT NULL,
    display_name         TEXT NOT NULL,
    password_hash        TEXT NOT NULL,
    roles                TEXT NOT NULL,               -- comma separated: ADMIN,STAFF,DOCTOR,AUDITOR
    enabled              BOOLEAN NOT NULL,
    must_change_password BOOLEAN NOT NULL,
    failed_logins        INTEGER NOT NULL DEFAULT 0,
    locked_until         TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL,
    last_login_at        TIMESTAMPTZ
);
CREATE UNIQUE INDEX app_user_username_lower ON app_user (lower(username));

-- Only the SHA-256 of the cookie value is stored.
CREATE TABLE auth_session (
    token_hash   TEXT PRIMARY KEY,
    user_id      TEXT NOT NULL REFERENCES app_user (id),
    csrf_token   TEXT NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX auth_session_user ON auth_session (user_id);

-- Append only: the trigger refuses UPDATE and DELETE (same function as for the PDFs).
CREATE TABLE audit_log (
    id          BIGSERIAL PRIMARY KEY,
    at          TIMESTAMPTZ NOT NULL,
    actor       TEXT NOT NULL,
    roles       TEXT NOT NULL,
    action      TEXT NOT NULL,
    target_type TEXT,
    target_id   TEXT,
    outcome     TEXT NOT NULL,
    ip          TEXT,
    detail      TEXT
);
CREATE INDEX audit_log_at ON audit_log (at DESC);
CREATE INDEX audit_log_actor ON audit_log (lower(actor), at DESC);
CREATE INDEX audit_log_action ON audit_log (action, at DESC);

CREATE TRIGGER audit_log_immutable BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION forbid_change();
