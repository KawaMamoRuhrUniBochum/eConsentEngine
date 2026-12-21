package org.example.consent.submission;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Exactly what the tablet sends at the end: answers, signature, time of signing.
 * It does not say who the patient is. That comes from the session.
 */
public class TabletSubmission {
    /** Same key on every retry of the same submission. */
    private String idempotencyKey;
    /** moduleKey -> answer. */
    private Map<String, Answer> answers = new LinkedHashMap<>();
    private SignaturePayload signature;
    /** The second legal representative, only for a session where two of them sign. The first one is in {@link #signature}. */
    private SignaturePayload secondSignature;
    private Instant signedAt;

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public Map<String, Answer> getAnswers() { return answers; }
    public void setAnswers(Map<String, Answer> answers) { this.answers = answers != null ? answers : new LinkedHashMap<>(); }
    public SignaturePayload getSignature() { return signature; }
    public void setSignature(SignaturePayload signature) { this.signature = signature; }
    public SignaturePayload getSecondSignature() { return secondSignature; }
    public void setSecondSignature(SignaturePayload secondSignature) { this.secondSignature = secondSignature; }
    public Instant getSignedAt() { return signedAt; }
    public void setSignedAt(Instant signedAt) { this.signedAt = signedAt; }
}
