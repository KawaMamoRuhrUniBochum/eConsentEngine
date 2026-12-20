package org.example.app.patient;

/** The hospital system could not be asked or answered with an error. The message is safe to show to staff (no patient data). */
public class PatientLookupException extends RuntimeException {
    public PatientLookupException(String message) { super(message); }
    public PatientLookupException(String message, Throwable cause) { super(message, cause); }
}
