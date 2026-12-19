package org.example.app.auth;

/** A token that must not be accepted. The message is for the log, never for the caller. */
public class JwtException extends RuntimeException {
    public JwtException(String message) { super(message); }
    public JwtException(String message, Throwable cause) { super(message, cause); }
}
