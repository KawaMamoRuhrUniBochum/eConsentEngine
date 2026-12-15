package org.example.app.domain;

public enum ConsentStatus {
    /** Built and valid. Waits for delivery to the target server (step 5). */
    READY,
    /** Built, but the validator reported errors. Needs review by staff. */
    FAILED_VALIDATION,
    /** The Consent could not be built at all. The signed submission is kept for review. */
    FAILED_BUILD
}
