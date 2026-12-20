package org.example.app.patient;

import java.time.LocalDate;

/** One patient as the hospital system returned it. Nothing of it is stored by this application except what staff put into a session. */
public record PatientRecord(String patientId, String caseNumber, String familyName, String givenName, LocalDate birthDate, String sex) {
    public String displayName() {
        String f = familyName == null ? "" : familyName.trim();
        String g = givenName == null ? "" : givenName.trim();
        if (f.isEmpty()) return g;
        return g.isEmpty() ? f : f + ", " + g;
    }
}
