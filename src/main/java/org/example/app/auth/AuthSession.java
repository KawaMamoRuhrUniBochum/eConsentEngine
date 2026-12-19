package org.example.app.auth;

import java.time.Instant;

/** A login. Only the SHA-256 of the cookie value is stored, so a copy of the database cannot be used to sign in. */
public record AuthSession(String tokenHash, String userId, String csrfToken, Instant createdAt, Instant expiresAt, Instant lastSeenAt) { }
