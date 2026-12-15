package org.example.app.domain;

import java.time.Instant;

/**
 * One patient at the tablet. Pins the form version, so a later change of the active form
 * cannot change what this patient sees. The patient never types their own identity.
 */
public final class ConsentSession {

    private final String id;
    private final String formVersionId;
    private final String patientRef;
    private final String organizationRef;
    private final String patientName;
    private final String institutionName;
    private final Instant createdAt;
    private final Instant expiresAt;
    private volatile SessionStatus status = SessionStatus.OPEN;

    public ConsentSession(String id, String formVersionId, String patientRef, String organizationRef,
                          String patientName, String institutionName, Instant createdAt, Instant expiresAt) {
        this.id = id;
        this.formVersionId = formVersionId;
        this.patientRef = patientRef;
        this.organizationRef = organizationRef;
        this.patientName = patientName;
        this.institutionName = institutionName;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getId() { return id; }
    public String getFormVersionId() { return formVersionId; }
    public String getPatientRef() { return patientRef; }
    public String getOrganizationRef() { return organizationRef; }
    public String getPatientName() { return patientName; }
    public String getInstitutionName() { return institutionName; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public SessionStatus getStatus() { return status; }
    public void setStatus(SessionStatus status) { this.status = status; }

    public boolean isExpiredAt(Instant now) { return !now.isBefore(expiresAt); }
}
