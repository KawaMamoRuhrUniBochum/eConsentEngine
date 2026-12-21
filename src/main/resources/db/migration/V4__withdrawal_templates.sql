-- The two gICS withdrawal templates (type REVOCATION) that the engine uses to deliver a Widerruf: one for a partial and one for a
-- complete withdrawal. They are uploaded by an administrator and are the same for all form versions.
CREATE TABLE gics_withdrawal_template (
    slot          TEXT PRIMARY KEY CHECK (slot IN ('PARTIAL', 'FULL')),
    template_key  TEXT NOT NULL,
    json          TEXT NOT NULL,
    sha256        TEXT NOT NULL,
    uploaded_at   TIMESTAMPTZ NOT NULL
);
