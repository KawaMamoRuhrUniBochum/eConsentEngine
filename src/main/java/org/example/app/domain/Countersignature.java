package org.example.app.domain;

import java.time.Instant;

/**
 * The signature of the person who explained the consent to the patient (doctor, study staff ...).
 * Immutable. The idempotency key lets a retry after a lost response be recognised.
 */
public final class Countersignature {
    private final String idempotencyKey;
    private final String signerName;
    private final String function;
    private final String format;
    private final byte[] imageData;
    private final Instant signedAt;
    private final Instant createdAt;

    public Countersignature(String idempotencyKey, String signerName, String function, String format,
                            byte[] imageData, Instant signedAt, Instant createdAt) {
        this.idempotencyKey = idempotencyKey;
        this.signerName = signerName;
        this.function = function;
        this.format = format;
        this.imageData = imageData != null ? imageData.clone() : new byte[0];
        this.signedAt = signedAt;
        this.createdAt = createdAt;
    }

    public String getIdempotencyKey() { return idempotencyKey; }
    public String getSignerName() { return signerName; }
    public String getFunction() { return function; }
    public String getFormat() { return format; }
    public byte[] getImageData() { return imageData.clone(); }
    public Instant getSignedAt() { return signedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
