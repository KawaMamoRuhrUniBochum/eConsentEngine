-- An administrator confirmed (with a reason) that a template with leftover placeholders may be used: JSON {reason, by, at, count}; NULL = no confirmation.
ALTER TABLE form_version ADD COLUMN placeholder_confirmation TEXT;
ALTER TABLE gics_withdrawal_template ADD COLUMN placeholder_confirmation TEXT;
