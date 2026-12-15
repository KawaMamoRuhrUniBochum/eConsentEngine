package org.example.app.domain;

import org.example.consent.submission.TabletSubmission;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The result of one submission. Immutable.
 * The original submission (answers, signature) is always kept, so a failure while building
 * or validating never loses what the patient signed.
 */
public final class StoredConsent {

    private final String id;
    private final String sessionId;
    private final String formVersionId;
    private final String idempotencyKey;
    private final ConsentStatus status;
    private final String consentJson;
    private final String textHash;
    private final List<String> messages;
    private final TabletSubmission submission;
    private final Instant signedAt;
    private final Instant createdAt;

    public StoredConsent(String id, String sessionId, String formVersionId, String idempotencyKey,
                         ConsentStatus status, String consentJson, String textHash, List<String> messages,
                         TabletSubmission submission, Instant signedAt, Instant createdAt) {
        this.id = id;
        this.sessionId = sessionId;
        this.formVersionId = formVersionId;
        this.idempotencyKey = idempotencyKey;
        this.status = status;
        this.consentJson = consentJson;
        this.textHash = textHash;
        this.messages = Collections.unmodifiableList(new ArrayList<>(messages != null ? messages : List.of()));
        this.submission = submission;
        this.signedAt = signedAt;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getSessionId() { return sessionId; }
    public String getFormVersionId() { return formVersionId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public ConsentStatus getStatus() { return status; }
    /** FHIR JSON, null when the status is FAILED_BUILD. */
    public String getConsentJson() { return consentJson; }
    /** SHA-256 of the consent text the patient saw, null when the status is FAILED_BUILD. */
    public String getTextHash() { return textHash; }
    public List<String> getMessages() { return messages; }
    public TabletSubmission getSubmission() { return submission; }
    public Instant getSignedAt() { return signedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
