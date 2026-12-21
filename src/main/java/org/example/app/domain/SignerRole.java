package org.example.app.domain;

/**
 * Who signs a form. PATIENT: the person the consent is about. GUARDIAN: the legal representatives (custodians, "Sorgeberechtigte")
 * sign for a minor; one or two of them, as staff decide at the start of the session.
 * The template does not say it (gICS keeps it in the domain, not in the template), so the admin sets it at upload.
 */
public enum SignerRole {
    PATIENT, GUARDIAN;

    /** null or blank gives PATIENT; anything else must be a name of this enum (case does not matter). */
    public static SignerRole of(String s) {
        if (s == null || s.isBlank()) return PATIENT;
        try { return valueOf(s.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("signerRole must be PATIENT or GUARDIAN"); }
    }
}
