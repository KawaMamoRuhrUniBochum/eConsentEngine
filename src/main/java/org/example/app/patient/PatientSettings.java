package org.example.app.patient;

import java.nio.charset.Charset;
import java.time.Duration;

/** econsent.patients.* */
public record PatientSettings(
        String host, int port, boolean tls, Duration timeout, Charset charset,
        String sendingApplication, String sendingFacility, String receivingApplication, String receivingFacility,
        String caseNumberQueryField,   // where the case number goes in the query, e.g. @PV1.19 or @PID.18
        String identifierType,         // PID-3 type code to take as patient id (e.g. PI); empty = first identifier
        int maxResults,
        String patientRefPrefix) {     // put in front of the patient id to make the patient reference, e.g. "Patient/"
    public PatientSettings {
        if (host == null || host.isBlank()) throw new IllegalArgumentException("econsent.patients.hl7.host is required");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("econsent.patients.hl7.port is not a valid port");
        if (maxResults < 1) maxResults = 1;
        if (caseNumberQueryField == null || caseNumberQueryField.isBlank()) caseNumberQueryField = "@PV1.19";
        if (!caseNumberQueryField.startsWith("@")) caseNumberQueryField = "@" + caseNumberQueryField;
        if (patientRefPrefix == null) patientRefPrefix = "";
    }
}
