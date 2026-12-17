package org.example.app.domain;

public enum SessionStatus {
    /** Waiting for the patient. */
    OPEN,
    /** A submission was stored. */
    SUBMITTED,
    /** Staff cancelled it before the patient submitted. */
    CANCELLED
}
