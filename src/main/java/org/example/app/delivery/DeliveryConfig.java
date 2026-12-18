package org.example.app.delivery;

import java.time.Duration;

/** Worker settings (econsent.delivery.*). */
public record DeliveryConfig(Duration pollInterval, int maxAttempts, Duration backoffBase, Duration backoffMax) {
    public static DeliveryConfig defaults() {
        return new DeliveryConfig(Duration.ofSeconds(10), 8, Duration.ofSeconds(30), Duration.ofMinutes(30));
    }

    public DeliveryConfig {
        if (pollInterval == null || pollInterval.isZero() || pollInterval.isNegative()) throw new IllegalArgumentException("poll interval must be positive");
        if (maxAttempts < 1) throw new IllegalArgumentException("max attempts must be at least 1");
        if (backoffBase == null || backoffBase.isNegative()) throw new IllegalArgumentException("backoff base must not be negative");
        if (backoffMax == null || backoffMax.compareTo(backoffBase) < 0) throw new IllegalArgumentException("backoff max must not be below the base");
    }
}
