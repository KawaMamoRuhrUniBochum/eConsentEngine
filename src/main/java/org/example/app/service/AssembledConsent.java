package org.example.app.service;

import java.util.List;

/** A Consent built by the engine: FHIR JSON, hash of the text shown to the patient, validation outcome. */
public final class AssembledConsent {
    private final String consentJson;
    private final String textHash;
    private final boolean valid;
    private final List<String> messages;
    private final String narrativeHtml;

    public AssembledConsent(String consentJson, String textHash, boolean valid, List<String> messages) {
        this(consentJson, textHash, valid, messages, null);
    }

    public AssembledConsent(String consentJson, String textHash, boolean valid, List<String> messages, String narrativeHtml) {
        this.consentJson = consentJson;
        this.textHash = textHash;
        this.valid = valid;
        this.messages = messages != null ? messages : List.of();
        this.narrativeHtml = narrativeHtml;
    }

    /** The XHTML text of the Consent (Consent.text.div), i.e. what was signed. Null when not available. */
    public String getNarrativeHtml() { return narrativeHtml; }

    public String getConsentJson() { return consentJson; }
    public String getTextHash() { return textHash; }
    public boolean isValid() { return valid; }
    public List<String> getMessages() { return messages; }
}
