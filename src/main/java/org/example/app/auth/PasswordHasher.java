package org.example.app.auth;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * PBKDF2-HMAC-SHA256 with a random salt per password (from the JDK, no extra library). Format:
 * {@code pbkdf2-sha256$iterations$salt$hash} (Base64). The iteration count is stored with every hash, so it can be raised
 * later and old hashes still work (and are replaced at the next successful login, see {@link #needsRehash}).
 */
public final class PasswordHasher {
    public static final int DEFAULT_ITERATIONS = 600_000;   // OWASP recommendation for PBKDF2-HMAC-SHA256
    private static final String PREFIX = "pbkdf2-sha256";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;

    private final int iterations;
    private final SecureRandom random = new SecureRandom();

    public PasswordHasher(int iterations) {
        if (iterations < 1000) throw new IllegalArgumentException("iterations must be at least 1000");
        this.iterations = iterations;
    }

    public PasswordHasher() { this(DEFAULT_ITERATIONS); }

    public String hash(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] h = derive(password, salt, iterations);
        return PREFIX + "$" + iterations + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(h);
    }

    public boolean verify(String password, String stored) {
        if (password == null || stored == null) return false;
        String[] p = stored.split("\\$");
        if (p.length != 4 || !PREFIX.equals(p[0])) return false;
        try {
            int it = Integer.parseInt(p[1]);
            byte[] salt = Base64.getDecoder().decode(p[2]);
            byte[] expected = Base64.getDecoder().decode(p[3]);
            return MessageDigest.isEqual(expected, derive(password, salt, it));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean needsRehash(String stored) {
        String[] p = stored == null ? new String[0] : stored.split("\\$");
        if (p.length != 4 || !PREFIX.equals(p[0])) return true;
        try { return Integer.parseInt(p[1]) < iterations; } catch (NumberFormatException e) { return true; }
    }

    private static byte[] derive(String password, byte[] salt, int it) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, it, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available", e);
        } finally {
            spec.clearPassword();
        }
    }
}
