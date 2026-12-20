package org.example.app.web;

import org.example.app.patient.MllpPatientLookup;
import org.example.app.patient.PatientLookup;
import org.example.app.patient.PatientLookupService;
import org.example.app.patient.PatientSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.Charset;
import java.time.Clock;
import java.time.Duration;

/** econsent.patients.*: where staff can look patients up. Default: nowhere (staff type the patient reference). */
@Configuration
public class PatientConfig {

    @Bean
    PatientLookupService patientLookupService(Clock clock,
            @Value("${econsent.patients.lookup:none}") String kind,
            @Value("${econsent.patients.hl7.host:}") String host,
            @Value("${econsent.patients.hl7.port:0}") int port,
            @Value("${econsent.patients.hl7.tls:false}") boolean tls,
            @Value("${econsent.patients.hl7.timeout-seconds:10}") int timeoutSeconds,
            @Value("${econsent.patients.hl7.charset:UTF-8}") String charset,
            @Value("${econsent.patients.hl7.sending-application:ECONSENT}") String sendingApplication,
            @Value("${econsent.patients.hl7.sending-facility:}") String sendingFacility,
            @Value("${econsent.patients.hl7.receiving-application:MIRTH}") String receivingApplication,
            @Value("${econsent.patients.hl7.receiving-facility:}") String receivingFacility,
            @Value("${econsent.patients.hl7.case-number-field:@PV1.19}") String caseNumberField,
            @Value("${econsent.patients.hl7.identifier-type:}") String identifierType,
            @Value("${econsent.patients.max-results:20}") int maxResults,
            @Value("${econsent.patients.ref-prefix:Patient/}") String refPrefix) {
        String k = kind == null ? "none" : kind.trim().toLowerCase(java.util.Locale.ROOT);
        switch (k) {
            case "", "none" -> { return new PatientLookupService(null, refPrefix, maxResults); }
            case "hl7v2-mllp" -> {
                Charset cs;
                try { cs = Charset.forName(charset); }
                catch (RuntimeException e) { throw new IllegalStateException("econsent.patients.hl7.charset is not a known character set: " + charset); }
                PatientSettings s = new PatientSettings(host, port, tls, Duration.ofSeconds(Math.max(1, timeoutSeconds)), cs,
                        sendingApplication, sendingFacility, receivingApplication, receivingFacility, caseNumberField, identifierType, maxResults, refPrefix);
                PatientLookup lookup = new MllpPatientLookup(s, clock);
                return new PatientLookupService(lookup, refPrefix, maxResults);
            }
            default -> throw new IllegalStateException("econsent.patients.lookup must be none or hl7v2-mllp, not: " + kind);
        }
    }
}
