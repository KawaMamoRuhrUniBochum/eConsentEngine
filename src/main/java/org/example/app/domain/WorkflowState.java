package org.example.app.domain;

/** Where a stored consent stands for the staff. Derived, never stored. */
public enum WorkflowState {
    /** Built and valid, the patient has signed, the informing person has not. */
    AWAITING_COUNTERSIGNATURE,
    /** Both have signed. Only these are meant to be delivered. */
    COMPLETE,
    /** The Consent could not be built or did not validate. The submission is kept, a person has to look. */
    NEEDS_ATTENTION
}
