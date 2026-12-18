package org.example.app.delivery;

/** A delivery attempt failed. retryable: trying again later may work (network, 5xx, 429); otherwise an admin has to look at it. */
public class DeliveryException extends Exception {
    private final boolean retryable;

    public DeliveryException(String message, boolean retryable) { super(message); this.retryable = retryable; }
    public DeliveryException(String message, boolean retryable, Throwable cause) { super(message, cause); this.retryable = retryable; }

    public boolean isRetryable() { return retryable; }
}
