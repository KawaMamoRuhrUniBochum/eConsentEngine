-- Who signs a form: the patient (default) or the legal representatives of a minor. Set by the admin at upload.
ALTER TABLE form_version ADD COLUMN signer_role VARCHAR(16) NOT NULL DEFAULT 'PATIENT' CHECK (signer_role IN ('PATIENT', 'GUARDIAN'));

-- How many legal representatives sign this session (1 or 2). Chosen by staff; only for a form whose signer role is GUARDIAN.
ALTER TABLE consent_session ADD COLUMN guardian_count INTEGER CHECK (guardian_count IN (1, 2));
