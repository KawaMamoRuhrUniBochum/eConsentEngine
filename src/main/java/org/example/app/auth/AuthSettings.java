package org.example.app.auth;

import java.time.Duration;

/** Values of econsent.auth.* */
public record AuthSettings(String mode, int maxFailedLogins, Duration lockDuration, Duration idleTimeout, Duration absoluteTimeout,
                           boolean secureCookie, String initialAdminPassword, int pbkdf2Iterations) {
    public static final String OFF = "off";
    public static final String LOCAL = "local";
    public static final String OIDC = "oidc";

    public static AuthSettings defaults() {
        return new AuthSettings(LOCAL, 5, Duration.ofMinutes(15), Duration.ofMinutes(30), Duration.ofHours(12), false, null,
                PasswordHasher.DEFAULT_ITERATIONS);
    }
}
