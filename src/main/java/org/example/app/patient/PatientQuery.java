package org.example.app.patient;

import java.time.LocalDate;

/** Search by case number (Fallnummer), or by family name together with the birth date. The given name only narrows the result. */
public record PatientQuery(String caseNumber, String familyName, String givenName, LocalDate birthDate) {
    public PatientQuery {
        caseNumber = clean(caseNumber);
        familyName = clean(familyName);
        givenName = clean(givenName);
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** Throws IllegalArgumentException (a 400 for the caller) when the combination is not allowed. */
    public void check() {
        if (caseNumber != null) {
            if (caseNumber.length() > 40) throw new IllegalArgumentException("The case number is too long");
            return;
        }
        if (familyName == null || birthDate == null) {
            throw new IllegalArgumentException("Enter the case number, or the family name together with the birth date");
        }
        if (familyName.length() > 80 || (givenName != null && givenName.length() > 80)) throw new IllegalArgumentException("The name is too long");
        if (birthDate.isAfter(LocalDate.now()) || birthDate.isBefore(LocalDate.of(1880, 1, 1))) throw new IllegalArgumentException("The birth date is not plausible");
    }
}
