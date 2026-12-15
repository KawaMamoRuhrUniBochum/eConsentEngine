package org.example.app.service;

import java.util.List;

/** A Consent built by the engine: FHIR JSON, hash of the text shown to the patient, validation outcome. */
public final class AssembledConsent {
    private final String consentJson;
    private final String textHash;
    private final boolean valid;
    private final List<String> messages;

    public AssembledConsent(String consentJson, String textHash, boolean valid, List<String> messages) {
        this.consentJson = consentJson;
        this.textHash = textHash;
        this.valid = valid;
        this.messages = messages != null ? messages : List.of();
    }

    public String getConsentJson() { return consentJson; }
    public String getTextHash() { return textHash; }
    public boolean isValid() { return valid; }
    public List<String> getMessages() { return messages; }
}
