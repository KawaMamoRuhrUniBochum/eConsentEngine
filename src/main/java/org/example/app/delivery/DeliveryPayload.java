package org.example.app.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Everything a target needs about one complete consent. answers: module key ("domain;name;version") to true for "Ja".
 * Signatures are base64 images (as captured), the PDF is the final (sealed) file.
 * revokesConsentId / revokedConsentJson / revokedSignedAt: set when this consent is a Widerruf; the consent it withdraws (null otherwise).
 * withdrawnModules: the modules answered yes in the withdrawn consent and no now; modulePolicies: policy keys of every module of the template.
 */
public record DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                              String consentJson, Instant signedAt, Map<String, Boolean> answers,
                              String patientSignatureBase64, String patientSignerName,
                              String countersignerName, String countersignerFunction, Instant countersignedAt,
                              String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed,
                              List<ModuleRef> modules, String revokesConsentId, String revokedConsentJson,
                              Instant revokedSignedAt, List<String> withdrawnModules, Map<String, List<String>> modulePolicies,
                              List<GuardianSignature> guardians, List<FreeTextDef> freeTextDefs) {

    /** A free text field of the template (gICS "custom field"): name as in the template, type STRING or DATE, date format. */
    public record FreeTextDef(String name, String type, String format) { }

    /** The 24-argument form from before the free text fields: none are sent. */
    public DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                           String consentJson, Instant signedAt, Map<String, Boolean> answers,
                           String patientSignatureBase64, String patientSignerName,
                           String countersignerName, String countersignerFunction, Instant countersignedAt,
                           String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed,
                           List<ModuleRef> modules, String revokesConsentId, String revokedConsentJson,
                           Instant revokedSignedAt, List<String> withdrawnModules, Map<String, List<String>> modulePolicies,
                           List<GuardianSignature> guardians) {
        this(consentId, templateKey, patientRef, patientName, institutionName, consentJson, signedAt, answers,
                patientSignatureBase64, patientSignerName, countersignerName, countersignerFunction, countersignedAt,
                countersignatureBase64, pdf, pdfSha256, pdfSealed, modules, revokesConsentId, revokedConsentJson, revokedSignedAt,
                withdrawnModules, modulePolicies, guardians, List.of());
    }

    /**
     * A legal representative who signed for the patient (a minor). number is 1 or 2.
     * When there are guardians, patientSignatureBase64 and patientSignerName are null: the patient did not sign.
     */
    public record GuardianSignature(int number, String name, String signatureBase64, Instant signedAt) { }

    /** The 23-argument form from before guardian signing: nobody signed as guardian. */
    public DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                           String consentJson, Instant signedAt, Map<String, Boolean> answers,
                           String patientSignatureBase64, String patientSignerName,
                           String countersignerName, String countersignerFunction, Instant countersignedAt,
                           String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed,
                           List<ModuleRef> modules, String revokesConsentId, String revokedConsentJson,
                           Instant revokedSignedAt, List<String> withdrawnModules, Map<String, List<String>> modulePolicies) {
        this(consentId, templateKey, patientRef, patientName, institutionName, consentJson, signedAt, answers,
                patientSignatureBase64, patientSignerName, countersignerName, countersignerFunction, countersignedAt,
                countersignatureBase64, pdf, pdfSha256, pdfSealed, modules, revokesConsentId, revokedConsentJson, revokedSignedAt,
                withdrawnModules, modulePolicies, List.of());
    }

    /** A module of the template: key "domain;name;version" and whether it has policies (a question) or is only text. */
    public record ModuleRef(String key, boolean hasPolicies) { }

    /** Without the module list of the template (then only the answered modules are known). */
    public DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                           String consentJson, Instant signedAt, Map<String, Boolean> answers,
                           String patientSignatureBase64, String patientSignerName,
                           String countersignerName, String countersignerFunction, Instant countersignedAt,
                           String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed) {
        this(consentId, templateKey, patientRef, patientName, institutionName, consentJson, signedAt, answers,
                patientSignatureBase64, patientSignerName, countersignerName, countersignerFunction, countersignedAt,
                countersignatureBase64, pdf, pdfSha256, pdfSealed, List.of(), null, null, null, List.of(), Map.of());
    }

    /** With the module list, for an ordinary consent. */
    public DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                           String consentJson, Instant signedAt, Map<String, Boolean> answers,
                           String patientSignatureBase64, String patientSignerName,
                           String countersignerName, String countersignerFunction, Instant countersignedAt,
                           String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed,
                           List<ModuleRef> modules) {
        this(consentId, templateKey, patientRef, patientName, institutionName, consentJson, signedAt, answers,
                patientSignatureBase64, patientSignerName, countersignerName, countersignerFunction, countersignedAt,
                countersignatureBase64, pdf, pdfSha256, pdfSealed, modules, null, null, null, List.of(), Map.of());
    }

    /** With the data of a Widerruf (kept for the older 19-argument callers). */
    public DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                           String consentJson, Instant signedAt, Map<String, Boolean> answers,
                           String patientSignatureBase64, String patientSignerName,
                           String countersignerName, String countersignerFunction, Instant countersignedAt,
                           String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed,
                           List<ModuleRef> modules, String revokesConsentId, String revokedConsentJson) {
        this(consentId, templateKey, patientRef, patientName, institutionName, consentJson, signedAt, answers,
                patientSignatureBase64, patientSignerName, countersignerName, countersignerFunction, countersignedAt,
                countersignatureBase64, pdf, pdfSha256, pdfSealed, modules, revokesConsentId, revokedConsentJson, null, List.of(), Map.of());
    }
}
