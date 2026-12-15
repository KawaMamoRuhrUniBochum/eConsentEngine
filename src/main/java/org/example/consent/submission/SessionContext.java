package org.example.consent.submission;

/** What the backend knows about the session. The tablet cannot change any of it. */
public class SessionContext {
    private String patientId;
    private String patientName;
    private String organizationId;
    private String organizationName;
    private String institutionName;
    private String sourceReference;

    public SessionContext(String patientId, String organizationId) {
        this.patientId = patientId;
        this.organizationId = organizationId;
    }

    public String getPatientId() { return patientId; }
    public String getOrganizationId() { return organizationId; }
    public String getPatientName() { return patientName; }
    public SessionContext patientName(String v) { this.patientName = v; return this; }
    public String getOrganizationName() { return organizationName; }
    public SessionContext organizationName(String v) { this.organizationName = v; return this; }
    public String getInstitutionName() { return institutionName; }
    public SessionContext institutionName(String v) { this.institutionName = v; return this; }
    public String getSourceReference() { return sourceReference; }
    public SessionContext sourceReference(String v) { this.sourceReference = v; return this; }
}
