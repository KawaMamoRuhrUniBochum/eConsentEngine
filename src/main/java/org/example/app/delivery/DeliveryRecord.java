package org.example.app.delivery;

import java.time.Instant;

/** The delivery state of one consent for one target. Changed only by DeliveryService (under its lock). */
public final class DeliveryRecord {
    private final String consentId;
    private final String target;
    private DeliveryStatus status = DeliveryStatus.PENDING;
    private int attempts;
    private String lastError;
    private Instant lastAttemptAt;
    private Instant nextAttemptAt;
    private Instant sentAt;
    private String remoteRef;
    private final Instant createdAt;

    public DeliveryRecord(String consentId, String target, Instant now) {
        this.consentId = consentId;
        this.target = target;
        this.createdAt = now;
        this.nextAttemptAt = now;
    }

    /** Rebuilds a record from the database. */
    public static DeliveryRecord restore(String consentId, String target, DeliveryStatus status, int attempts, String lastError,
                                         Instant lastAttemptAt, Instant nextAttemptAt, Instant sentAt, String remoteRef, Instant createdAt) {
        DeliveryRecord r = new DeliveryRecord(consentId, target, createdAt);
        r.status = status; r.attempts = attempts; r.lastError = lastError; r.lastAttemptAt = lastAttemptAt;
        r.nextAttemptAt = nextAttemptAt; r.sentAt = sentAt; r.remoteRef = remoteRef;
        return r;
    }

    public String getConsentId() { return consentId; }
    public String getTarget() { return target; }
    public synchronized DeliveryStatus getStatus() { return status; }
    public synchronized int getAttempts() { return attempts; }
    public synchronized String getLastError() { return lastError; }
    public synchronized Instant getLastAttemptAt() { return lastAttemptAt; }
    public synchronized Instant getNextAttemptAt() { return nextAttemptAt; }
    public synchronized Instant getSentAt() { return sentAt; }
    public synchronized String getRemoteRef() { return remoteRef; }
    public Instant getCreatedAt() { return createdAt; }

    synchronized void sent(Instant now, String ref) {
        attempts++; lastAttemptAt = now; sentAt = now; status = DeliveryStatus.SENT; lastError = null; remoteRef = ref; nextAttemptAt = null;
    }
    synchronized void failedAttempt(Instant now, String error, Instant next) {
        attempts++; lastAttemptAt = now; lastError = error;
        if (next == null) { status = DeliveryStatus.FAILED; nextAttemptAt = null; } else { status = DeliveryStatus.PENDING; nextAttemptAt = next; }
    }
    synchronized void reset(Instant now) { status = DeliveryStatus.PENDING; attempts = 0; nextAttemptAt = now; }
}
