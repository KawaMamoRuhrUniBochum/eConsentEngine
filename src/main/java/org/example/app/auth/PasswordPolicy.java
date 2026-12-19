package org.example.app.auth;

import java.util.Locale;

/** Rules for new passwords. Length counts more than complexity (NIST SP 800-63B). */
public final class PasswordPolicy {
    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    private PasswordPolicy() { }

    /** @throws AuthException (PASSWORD_POLICY) with a message that can be shown to the person */
    public static void check(String password, String username) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw new AuthException(AuthException.Kind.PASSWORD_POLICY, "The password needs at least " + MIN_LENGTH + " characters.");
        }
        if (password.length() > MAX_LENGTH) {
            throw new AuthException(AuthException.Kind.PASSWORD_POLICY, "The password may have at most " + MAX_LENGTH + " characters.");
        }
        if (username != null && !username.isBlank() && password.toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT))) {
            throw new AuthException(AuthException.Kind.PASSWORD_POLICY, "The password must not contain the user name.");
        }
        if (password.chars().distinct().count() < 5) {
            throw new AuthException(AuthException.Kind.PASSWORD_POLICY, "The password is too simple.");
        }
    }
}
