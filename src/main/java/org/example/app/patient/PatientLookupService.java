package org.example.app.patient;

import java.util.List;

/** The staff-facing side: refuses bad queries, makes the patient reference, says whether lookup is configured at all. */
public class PatientLookupService {
    public record Hit(String patientId, String patientRef, String caseNumber, String familyName, String givenName, String birthDate, String sex) { }
    public record Result(List<Hit> patients, boolean truncated) { }

    private final PatientLookup lookup; // null = not configured
    private final String refPrefix;
    private final int maxResults;

    public PatientLookupService(PatientLookup lookup, String refPrefix, int maxResults) {
        this.lookup = lookup;
        this.refPrefix = refPrefix == null ? "" : refPrefix;
        this.maxResults = Math.max(1, maxResults);
    }

    public boolean enabled() { return lookup != null; }

    public String describe() { return lookup == null ? "" : lookup.describe(); }

    public Result search(PatientQuery q) {
        if (lookup == null) throw new PatientLookupException("The patient lookup is not configured (econsent.patients.lookup)");
        q.check();
        List<PatientRecord> found = lookup.search(q);
        boolean truncated = found.size() > maxResults;
        List<Hit> hits = found.stream().limit(maxResults).map(p -> new Hit(p.patientId(), refPrefix + p.patientId(), p.caseNumber(),
                p.familyName(), p.givenName(), p.birthDate() == null ? null : p.birthDate().toString(), p.sex())).toList();
        return new Result(hits, truncated);
    }
}
