-- eConsent engine, first schema. Everything the application keeps: form versions, policy catalog, sessions,
-- consents with both signatures, PDFs and the delivery queue.

CREATE TABLE form_version (
    id            TEXT PRIMARY KEY,
    template_key  TEXT        NOT NULL,
    template_json TEXT        NOT NULL,
    profile_json  TEXT        NOT NULL,
    status        TEXT        NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'RETIRED')),
    created_at    TIMESTAMPTZ NOT NULL,
    activated_at  TIMESTAMPTZ,
    created_from  TEXT,
    validity      JSONB       NOT NULL DEFAULT '[]'::jsonb
);
CREATE INDEX form_version_template_key ON form_version (template_key);

CREATE TABLE policy_catalog (
    code             TEXT PRIMARY KEY,
    display          TEXT,
    duration_years   INTEGER,
    inclusive_end_day BOOLEAN,
    source           TEXT,
    updated_at       TIMESTAMPTZ NOT NULL
);

CREATE TABLE consent_session (
    id               TEXT PRIMARY KEY,
    form_version_id  TEXT        NOT NULL REFERENCES form_version (id),
    patient_ref      TEXT        NOT NULL,
    organization_ref TEXT,
    patient_name     TEXT,
    institution_name TEXT,
    created_at       TIMESTAMPTZ NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    status           TEXT        NOT NULL CHECK (status IN ('OPEN', 'SUBMITTED', 'CANCELLED'))
);
CREATE INDEX consent_session_created ON consent_session (created_at);

-- One consent per session (UNIQUE): two submissions at the same time cannot both be stored.
CREATE TABLE stored_consent (
    id               TEXT PRIMARY KEY,
    session_id       TEXT        NOT NULL UNIQUE REFERENCES consent_session (id),
    form_version_id  TEXT        NOT NULL REFERENCES form_version (id),
    idempotency_key  TEXT,
    status           TEXT        NOT NULL,
    consent_json     TEXT,
    text_hash        TEXT,
    messages         JSONB       NOT NULL DEFAULT '[]'::jsonb,
    submission       JSONB       NOT NULL,
    signed_at        TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL,
    narrative_html   TEXT,
    -- countersignature (the person who informed the patient); all NULL until it is given
    cs_idempotency_key TEXT,
    cs_signer_name   TEXT,
    cs_function      TEXT,
    cs_format        TEXT,
    cs_image         BYTEA,
    cs_signed_at     TIMESTAMPTZ,
    cs_created_at    TIMESTAMPTZ
);

-- The PDF of a complete consent. Written once; the hash is the proof that it was not changed.
CREATE TABLE consent_pdf (
    consent_id       TEXT PRIMARY KEY REFERENCES stored_consent (id),
    bytes            BYTEA       NOT NULL,
    sha256           TEXT        NOT NULL,
    sealed           BOOLEAN     NOT NULL,
    seal_description TEXT,
    created_at       TIMESTAMPTZ NOT NULL
);
CREATE INDEX consent_pdf_sha256 ON consent_pdf (lower(sha256));

CREATE TABLE delivery_record (
    consent_id      TEXT        NOT NULL REFERENCES stored_consent (id),
    target          TEXT        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    attempts        INTEGER     NOT NULL DEFAULT 0,
    last_error      TEXT,
    last_attempt_at TIMESTAMPTZ,
    next_attempt_at TIMESTAMPTZ,
    sent_at         TIMESTAMPTZ,
    remote_ref      TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consent_id, target)
);

-- Protection of the evidence: a PDF is never changed or deleted, a consent is never deleted and,
-- once stored, only its countersignature can be added (once).
CREATE FUNCTION forbid_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% on % is not allowed: stored evidence is never changed or deleted', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER consent_pdf_immutable BEFORE UPDATE OR DELETE ON consent_pdf
    FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE FUNCTION protect_stored_consent() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'DELETE on stored_consent is not allowed: stored evidence is never deleted';
    END IF;
    IF OLD.cs_created_at IS NOT NULL THEN
        RAISE EXCEPTION 'The countersignature of consent % is already set and cannot be changed', OLD.id;
    END IF;
    IF (NEW.id, NEW.session_id, NEW.form_version_id, NEW.idempotency_key, NEW.status, NEW.consent_json, NEW.text_hash,
        NEW.messages, NEW.submission, NEW.signed_at, NEW.created_at, NEW.narrative_html)
       IS DISTINCT FROM
       (OLD.id, OLD.session_id, OLD.form_version_id, OLD.idempotency_key, OLD.status, OLD.consent_json, OLD.text_hash,
        OLD.messages, OLD.submission, OLD.signed_at, OLD.created_at, OLD.narrative_html) THEN
        RAISE EXCEPTION 'The signed content of consent % cannot be changed', OLD.id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER stored_consent_protect BEFORE UPDATE OR DELETE ON stored_consent
    FOR EACH ROW EXECUTE FUNCTION protect_stored_consent();
