-- Widerruf (revocation): a session can withdraw an earlier consent. The revocation is an ordinary session and consent
-- (patient signature, countersignature, PDF, delivery) that points at the consent it withdraws.
ALTER TABLE consent_session ADD COLUMN revokes_consent_id TEXT REFERENCES stored_consent (id);

-- A consent has at most one revocation that is not cancelled (two staff members cannot start two at the same time).
CREATE UNIQUE INDEX consent_session_one_revocation
    ON consent_session (revokes_consent_id)
    WHERE revokes_consent_id IS NOT NULL AND status <> 'CANCELLED';
