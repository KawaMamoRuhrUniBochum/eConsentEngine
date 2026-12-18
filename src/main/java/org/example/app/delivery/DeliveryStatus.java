package org.example.app.delivery;

public enum DeliveryStatus {
    /** Waiting for the first or the next attempt. */
    PENDING,
    /** The target accepted it. */
    SENT,
    /** Given up (not retryable, or too many attempts). An admin can retry. */
    FAILED
}
