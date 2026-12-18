package org.example.app.domain;

public enum FormVersionStatus {
    /** Uploaded, not yet usable: validity periods may still be missing. Never offered to a tablet. */
    DRAFT,
    /** Can be offered to a tablet. */
    ACTIVE,
    /** Kept for existing sessions and consents, no new sessions. */
    RETIRED
}
