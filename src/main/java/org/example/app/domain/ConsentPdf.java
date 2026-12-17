package org.example.app.domain;

import java.time.Instant;

/**
 * The PDF of a complete consent, exactly as it was created. Never changed afterwards: the SHA-256 is the
 * hash of these bytes, so a PDF can be checked against it later.
 */
public final class ConsentPdf {
    private final String consentId;
    private final byte[] bytes;
    private final String sha256;
    private final boolean sealed;
    private final String sealDescription;
    private final Instant createdAt;

    public ConsentPdf(String consentId, byte[] bytes, String sha256, boolean sealed, String sealDescription, Instant createdAt) {
        this.consentId = consentId;
        this.bytes = bytes.clone();
        this.sha256 = sha256;
        this.sealed = sealed;
        this.sealDescription = sealDescription;
        this.createdAt = createdAt;
    }

    public String getConsentId() { return consentId; }
    public byte[] getBytes() { return bytes.clone(); }
    public int getSize() { return bytes.length; }
    public String getSha256() { return sha256; }
    /** True when the PDF carries an electronic seal (PAdES). */
    public boolean isSealed() { return sealed; }
    public String getSealDescription() { return sealDescription; }
    public Instant getCreatedAt() { return createdAt; }
}
