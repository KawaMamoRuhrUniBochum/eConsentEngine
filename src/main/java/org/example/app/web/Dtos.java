package org.example.app.web;

import org.example.app.domain.ConsentStatus;
import org.example.app.domain.WorkflowState;
import org.example.app.domain.FormVersionStatus;
import org.example.consent.form.FormBlock;

import java.time.Instant;
import java.util.List;

/** Request and response bodies of the REST API. */
public final class Dtos {
    private Dtos() { }

    /** signerRole: PATIENT or GUARDIAN (legal representatives sign). */
    public record FormVersionDto(String id, String templateKey, FormVersionStatus status, Instant createdAt, Integer minAgeYears, Integer maxAgeYears,
                                 String signerRole) {
        public FormVersionDto(String id, String templateKey, FormVersionStatus status, Instant createdAt, Integer minAgeYears, Integer maxAgeYears) {
            this(id, templateKey, status, createdAt, minAgeYears, maxAgeYears, "PATIENT");
        }
        public FormVersionDto(String id, String templateKey, FormVersionStatus status, Instant createdAt) { this(id, templateKey, status, createdAt, null, null, "PATIENT"); }
    }

    public record UploadResultDto(FormVersionDto version, int blocks, int questions,
                                  java.util.List<String> dryRuns, java.util.List<String> warnings) { }

    /** patientBirthDate: ISO date (1980-02-29) or null. guardianCount: 1 or 2, required for a form signed by legal representatives, else null. */
    public record StartSessionRequest(String formVersionId, String patientRef, String organizationRef,
                               String patientName, String institutionName, String patientBirthDate, Integer guardianCount) {
        public StartSessionRequest(String formVersionId, String patientRef, String organizationRef, String patientName, String institutionName, String patientBirthDate) {
            this(formVersionId, patientRef, organizationRef, patientName, institutionName, patientBirthDate, null);
        }
        public StartSessionRequest(String formVersionId, String patientRef, String organizationRef, String patientName, String institutionName) {
            this(formVersionId, patientRef, organizationRef, patientName, institutionName, null, null);
        }
    }

    public record SessionDto(String sessionId, String formVersionId, Instant expiresAt) { }

    /** What the tablet renders. The blocks come in display order. */
    public record SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml,
                          List<FormBlock> blocks, RevocationDto revocation, String patientName, String patientBirthDate,
                          String signerRole, Integer guardianCount, SignatureDynamicsConfigDto signatureDynamics) {
        public SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks,
                              RevocationDto revocation, String patientName, String patientBirthDate, String signerRole, Integer guardianCount) {
            this(sessionId, templateKey, headerHtml, titleHtml, blocks, revocation, patientName, patientBirthDate, signerRole, guardianCount, null);
        }
        public SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks,
                              RevocationDto revocation, String patientName, String patientBirthDate) {
            this(sessionId, templateKey, headerHtml, titleHtml, blocks, revocation, patientName, patientBirthDate, "PATIENT", null);
        }
        public SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks) {
            this(sessionId, templateKey, headerHtml, titleHtml, blocks, null, null, null);
        }
        public SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks, RevocationDto revocation) {
            this(sessionId, templateKey, headerHtml, titleHtml, blocks, revocation, null, null);
        }
        public SessionFormDto(String sessionId, String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks, RevocationDto revocation, String patientName) {
            this(sessionId, templateKey, headerHtml, titleHtml, blocks, revocation, patientName, null);
        }
    }

    /** Present when the session is a Widerruf: what can be withdrawn (the questions answered yes). */
    public record RevocationDto(String originalConsentId, Instant originalSignedAt, List<String> acceptedModuleKeys) { }

    public record SubmissionResultDto(String consentId, ConsentStatus status, boolean replay) { }

    public record ConsentDto(String id, String sessionId, String formVersionId, ConsentStatus status,
                      List<String> messages, String textHash, Instant signedAt, Instant createdAt) { }

    public record ConsentSummaryDto(String id, String sessionId, String patientRef, String patientName,
                                    String institutionName, String templateKey, ConsentStatus status,
                                    WorkflowState workflowState, Instant signedAt, Instant countersignedAt,
                                    String countersignerName, String revokesConsentId, String revocationSessionId,
                                    String revocationConsentId) { }

    public record SignatureDto(String signerName, String function, String format, String imageBase64, Instant signedAt,
                               DynamicsSummaryDto dynamics) {
        public SignatureDto(String signerName, String function, String format, String imageBase64, Instant signedAt) {
            this(signerName, function, format, imageBase64, signedAt, null);
        }
    }

    /** What the tablet is told about recording how a signature is written (biometric data); `enabled` false means: record nothing. */
    public record SignatureDynamicsConfigDto(boolean enabled, String source, String notice, boolean pressure, boolean tilt, boolean twist,
                                             boolean contactSize, boolean deviceInfo, boolean coalesced) { }

    /** The summary of the stored dynamic signature data, without the strokes. `sha256` is also written into the PDF. */
    public record DynamicsSummaryDto(String source, String pointerType, int strokeCount, int pointCount, long durationMs, double samplesPerSecond,
                                     boolean pressure, boolean tilt, boolean twist, boolean contactSize,
                                     java.util.Map<String, String> device, String sha256, String text) {
        public static DynamicsSummaryDto of(org.example.consent.submission.SignatureDynamics d) {
            return d == null ? null : new DynamicsSummaryDto(d.getSource(), d.getPointerType(), d.getStrokeCount(), d.getPointCount(),
                    d.getDurationMs(), d.getSamplesPerSecond(), d.isPressureAvailable(), d.isTiltAvailable(), d.isTwistAvailable(),
                    d.isContactSizeAvailable(), d.getDevice(), d.strokesSha256(), d.summaryText());
        }
    }

    /** Everything needed to show and print the signed consent. */
    public record ConsentDocumentDto(ConsentSummaryDto consent, List<String> messages, String textHash,
                                     String narrativeHtml, SignatureDto patientSignature,
                                     SignatureDto countersignature, String revocationHtml,
                                     SignatureDto secondSignature, Integer guardianCount) {
        public ConsentDocumentDto(ConsentSummaryDto consent, List<String> messages, String textHash, String narrativeHtml,
                                  SignatureDto patientSignature, SignatureDto countersignature, String revocationHtml) {
            this(consent, messages, textHash, narrativeHtml, patientSignature, countersignature, revocationHtml, null, null);
        }
        public ConsentDocumentDto(ConsentSummaryDto consent, List<String> messages, String textHash, String narrativeHtml,
                                  SignatureDto patientSignature, SignatureDto countersignature) {
            this(consent, messages, textHash, narrativeHtml, patientSignature, countersignature, null, null, null);
        }
    }

    public record CountersignRequest(String idempotencyKey, String signerName, String function, String format,
                                     String imageBase64, Instant signedAt) { }

    public record CountersignResultDto(String consentId, WorkflowState workflowState, boolean replay) { }

    public record SessionSummaryDto(String sessionId, String patientRef, String patientName, String templateKey,
                                    Instant createdAt, Instant expiresAt, String state, String consentId,
                                    String revokesConsentId) { }

    public record PdfInfoDto(String consentId, String sha256, boolean sealed, String sealDescription, Instant createdAt, int size) { }

    public record VerifyResultDto(boolean known, String sha256, String consentId, Instant createdAt, boolean sealed) { }

    // ---- admin ----

    public record PolicyValidityDto(String code, String display, Integer durationYears, Boolean inclusiveEndDay,
                                    List<String> modules, String source) { }

    /** A form version as the admin sees it. missingCount > 0 blocks activation. legacyRules: made before per-version validity. */
    public record AdminFormVersionDto(String id, String templateKey, FormVersionStatus status, Instant createdAt,
                                      Instant activatedAt, String createdFrom, String templateSha256, String profileSha256,
                                      List<PolicyValidityDto> policies, int missingCount, boolean readyToActivate,
                                      boolean legacyRules, Integer minAgeYears, Integer maxAgeYears, String signerRole,
                                      List<PlaceholderDto> placeholders, PlaceholderConfirmationDto placeholderConfirmation) {
        public AdminFormVersionDto(String id, String templateKey, FormVersionStatus status, Instant createdAt,
                                   Instant activatedAt, String createdFrom, String templateSha256, String profileSha256,
                                   List<PolicyValidityDto> policies, int missingCount, boolean readyToActivate,
                                   boolean legacyRules, Integer minAgeYears, Integer maxAgeYears, String signerRole) {
            this(id, templateKey, status, createdAt, activatedAt, createdFrom, templateSha256, profileSha256, policies, missingCount,
                    readyToActivate, legacyRules, minAgeYears, maxAgeYears, signerRole, List.of(), null);
        }
    }

    /** Text of a template that the hospital still has to fill in or decide (kind PLACEHOLDER, CHOICE, RED, NOTE). */
    public record PlaceholderDto(String kind, String where, String text) { }

    public record PlaceholderConfirmationDto(String reason, String by, Instant at, int count) { }

    /** Both limits optional (null = no limit), whole years, inclusive. */
    public record AgeRangeRequest(Integer minAgeYears, Integer maxAgeYears) { }

    /** PATIENT or GUARDIAN. */
    public record SignerRoleRequest(String signerRole) { }

    public record AdminDraftDto(AdminFormVersionDto version, List<String> warnings) { }

    public record AdminActivationDto(AdminFormVersionDto version, int blocks, int questions,
                                     List<String> dryRuns, List<String> warnings) { }

    public record ValidityEntryRequest(String code, String display, Integer durationYears, Boolean inclusiveEndDay) { }

    public record SetValidityRequest(List<ValidityEntryRequest> rules) { }

    public record ActivateRequest(Boolean retireOthers, Boolean rememberInCatalog, String placeholderReason) {
        public ActivateRequest(Boolean retireOthers, Boolean rememberInCatalog) { this(retireOthers, rememberInCatalog, null); }
    }

    public record CatalogEntryDto(String code, String display, int durationYears, boolean inclusiveEndDay, Instant updatedAt) { }

    public record ImportRulesRequest(List<ValidityEntryRequest> rules, Boolean replace) { }

    public record ImportResultDto(int imported, List<CatalogEntryDto> catalog) { }

    // ---- delivery ----

    public record DeliveryRecordDto(String consentId, String patientRef, String patientName, String templateKey, String status,
                                    int attempts, String lastError, Instant lastAttemptAt, Instant nextAttemptAt,
                                    Instant sentAt, String remoteRef) { }

    public record DeliveryOverviewDto(boolean enabled, String target, String description, int pending, int sent, int failed,
                                      int maxAttempts, List<DeliveryRecordDto> records) { }

    public record DeliveryTestDto(boolean ok, String message) { }
}
