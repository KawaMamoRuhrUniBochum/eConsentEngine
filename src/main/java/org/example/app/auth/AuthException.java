package org.example.app.auth;

/** Login failed or the request is not allowed. The message is safe to show (it never says which part was wrong). */
public class AuthException extends RuntimeException {
    public enum Kind { BAD_CREDENTIALS, LOCKED, DISABLED, PASSWORD_POLICY, FORBIDDEN, CONFLICT }

    private final Kind kind;

    public AuthException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind getKind() { return kind; }
}
