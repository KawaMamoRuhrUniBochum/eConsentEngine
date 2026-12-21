-- The birth date of the patient (from the hospital system or entered by staff). Used to confirm the person at the tablet
-- and, later, to tell adults from minors. Optional.
ALTER TABLE consent_session ADD COLUMN patient_birth_date DATE;

-- Age range a form is meant for (whole years, inclusive, either limit optional). Advice for staff, never a block.
ALTER TABLE form_version ADD COLUMN min_age_years INTEGER CHECK (min_age_years BETWEEN 0 AND 120);
ALTER TABLE form_version ADD COLUMN max_age_years INTEGER CHECK (max_age_years BETWEEN 0 AND 120);
