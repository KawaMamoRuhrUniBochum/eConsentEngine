package org.example.app.patient;

import java.util.List;

/** Asks a hospital system who a patient is. Read only. */
public interface PatientLookup {
    /** At most the configured number of patients. Throws PatientLookupException when the system cannot be reached or refuses. */
    List<PatientRecord> search(PatientQuery query) throws PatientLookupException;

    /** Short text for the screen, e.g. "HL7 v2 über Mirth (10.1.2.3:6661)". */
    String describe();
}
