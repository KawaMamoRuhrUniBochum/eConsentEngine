package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.SessionStore;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SessionContext;
import org.example.consent.submission.SubmissionMapper;
import org.example.consent.submission.SubmissionProblem;
import org.example.consent.submission.SubmissionRejectedException;
import org.example.consent.submission.TabletSubmission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Phase B of the flow: staff start a session for a patient, the tablet loads the form and sends one
 * submission, the engine builds and stores the Consent.
 *
 * Guarantees:
 *  - one submission per session, a retry with the same idempotency key returns the stored result;
 *  - a submission that is rejected (incomplete form, bad signature) leaves the session open;
 *  - once a submission is accepted it is stored, even when building or validating the Consent fails.
 */
public class SessionService {

    private static final Logger logger = LoggerFactory.getLogger(SessionService.class);

    private org.example.consent.submission.SignatureDynamicsPolicy dynamicsPolicy = org.example.consent.submission.SignatureDynamicsPolicy.off();

    private final FormVersionStore formVersions;
    private final SessionStore sessions;
    private final ConsentStore consents;
    private final FormRuntime runtime;
    private final SubmissionMapper mapper;
    private final Clock clock;
    private final Supplier<String> ids;
    private final Duration sessionTtl;

    public SessionService(FormVersionStore formVersions, SessionStore sessions, ConsentStore consents,
                          FormRuntime runtime, SubmissionMapper mapper, Clock clock,
                          Supplier<String> ids, Duration sessionTtl) {
        this.formVersions = formVersions;
        this.sessions = sessions;
        this.consents = consents;
        this.runtime = runtime;
        this.mapper = mapper;
        this.clock = clock;
        this.ids = ids;
        this.sessionTtl = sessionTtl;
    }

    /** Result of a submission. replay is true when an earlier result with the same key was returned. */
    public record SubmissionOutcome(StoredConsent consent, boolean replay) { }

    public ConsentSession start(String formVersionId, String patientRef, String organizationRef,
                                String patientName, String institutionName) {
        return start(formVersionId, patientRef, organizationRef, patientName, institutionName, null);
    }

    public ConsentSession start(String formVersionId, String patientRef, String organizationRef,
                                String patientName, String institutionName, java.time.LocalDate patientBirthDate) {
        return start(formVersionId, patientRef, organizationRef, patientName, institutionName, patientBirthDate, null);
    }

    /**
     * @param guardianCount for a form signed by legal representatives: how many sign (1 or 2), decided by staff, no default.
     *                      Must be null for a form the patient signs.
     */
    public ConsentSession start(String formVersionId, String patientRef, String organizationRef,
                                String patientName, String institutionName, java.time.LocalDate patientBirthDate, Integer guardianCount) {
        if (patientBirthDate != null && (patientBirthDate.isAfter(java.time.LocalDate.now(clock)) || patientBirthDate.getYear() < 1900))
            throw new IllegalArgumentException("patientBirthDate is not plausible: " + patientBirthDate);
        if (isBlank(patientRef)) throw new IllegalArgumentException("patientRef is required");
        if (isBlank(organizationRef)) throw new IllegalArgumentException("organizationRef is required");
        FormVersion version = formVersions.find(formVersionId)
                .orElseThrow(() -> new NotFoundException("Form version not found: " + formVersionId));
        if (!version.isActive()) {
            throw new ConflictException("Form version is not active: " + formVersionId);
        }
        if (version.isGuardianForm()) {
            if (guardianCount == null || (guardianCount != 1 && guardianCount != 2))
                throw new IllegalArgumentException("guardianCount (1 or 2) is required for a form signed by legal representatives: staff must say how many have custody");
        } else if (guardianCount != null) {
            throw new IllegalArgumentException("guardianCount is only for a form signed by legal representatives");
        }
        Instant now = clock.instant();
        ConsentSession session = new ConsentSession(ids.get(), version.getId(), patientRef, organizationRef,
                patientName, institutionName, now, now.plus(sessionTtl), null, patientBirthDate, guardianCount);
        sessions.save(session);
        return session;
    }

    public ConsentSession getSession(String sessionId) {
        return sessions.find(sessionId).orElseThrow(() -> new NotFoundException("Session not found: " + sessionId));
    }

    /** The form for the tablet. Only while the session is open and not expired. */
    public FormDefinition getForm(String sessionId) {
        ConsentSession session = getSession(sessionId);
        if (session.getStatus() == SessionStatus.SUBMITTED) {
            throw new ConflictException("Session already submitted: " + sessionId);
        }
        if (session.getStatus() == SessionStatus.CANCELLED) {
            throw new ConflictException("Session was cancelled: " + sessionId);
        }
        if (session.isExpiredAt(clock.instant())) {
            throw new SessionExpiredException("Session expired: " + sessionId);
        }
        return runtime.formFor(formVersionOf(session), contextOf(session));
    }

    /**
     * @throws org.example.consent.submission.SubmissionRejectedException the submission is not acceptable, session stays open
     * @throws ConflictException the session already has a different submission
     * @throws SessionExpiredException the session ran out of time
     */
    /** What happens to dynamic signature data (biometric); off unless the deployment switches it on. */
    public void setDynamicsPolicy(org.example.consent.submission.SignatureDynamicsPolicy policy) {
        this.dynamicsPolicy = policy == null ? org.example.consent.submission.SignatureDynamicsPolicy.off() : policy;
    }

    public org.example.consent.submission.SignatureDynamicsPolicy dynamicsPolicy() { return dynamicsPolicy; }

    public SubmissionOutcome submit(String sessionId, TabletSubmission submission) {
        if (submission == null || isBlank(submission.getIdempotencyKey())) {
            throw new IllegalArgumentException("idempotencyKey is required");
        }
        // biometric data is thrown away unless switched on, and checked and summarised again when it is
        dynamicsPolicy.apply(submission);
        ConsentSession session = getSession(sessionId);

        // A retry after a lost response: same key, same result. Checked before expiry on purpose.
        StoredConsent existing = consents.findBySession(sessionId).orElse(null);
        if (existing != null) return resolveExisting(existing, submission);

        if (session.getStatus() == SessionStatus.CANCELLED) {
            throw new ConflictException("Session was cancelled: " + sessionId);
        }
        if (session.isExpiredAt(clock.instant())) {
            throw new SessionExpiredException("Session expired: " + sessionId);
        }

        FormVersion version = formVersionOf(session);
        SessionContext context = contextOf(session);
        FormDefinition form = runtime.formFor(version, context);
        RevocationInfo revocation = revocationInfo(session).orElse(null);
        // throws SubmissionRejectedException; a revocation may decline mandatory questions
        ConsentRequest request = mapper.toRequest(form, context, submission, revocation != null);
        if (revocation != null) checkRevocation(revocation, submission);

        StoredConsent candidate = buildStoredConsent(session, version, submission, request);
        StoredConsent stored = consents.saveIfSessionHasNone(candidate);
        if (stored != candidate) {
            // Another request for this session won the race.
            return resolveExisting(stored, submission);
        }
        session.setStatus(SessionStatus.SUBMITTED);
        sessions.save(session);
        logger.info("Consent {} stored for session {} with status {}", stored.getId(), sessionId, stored.getStatus());
        return new SubmissionOutcome(stored, false);
    }

    /** What a revocation session withdraws: the consent, when it was signed, and the questions that were answered YES (only those can be withdrawn). */
    public record RevocationInfo(String originalConsentId, Instant originalSignedAt, List<String> acceptedModuleKeys) { }

    /**
     * Staff start the Widerruf of a complete consent: a new session that the patient signs on the tablet.
     * Only the newest consent of a chain can be revoked (one that has no revocation yet, not even an open one).
     * The form version of the original is used even if a newer one is active now.
     * @throws NotFoundException unknown consent
     * @throws ConflictException not complete, already revoked, or nothing left to revoke
     */
    public ConsentSession startRevocation(String consentId) {
        StoredConsent original = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
        if (original.getWorkflowState() != WorkflowState.COMPLETE) {
            throw new ConflictException("Only a complete consent (both signatures) can be revoked (state " + original.getWorkflowState() + ")");
        }
        for (ConsentSession other : sessions.findAll()) {
            if (consentId.equals(other.getRevokesConsentId()) && other.getStatus() != SessionStatus.CANCELLED) {
                throw new ConflictException("This consent already has a revocation (session " + other.getId()
                        + (other.getStatus() == SessionStatus.OPEN ? "), cancel that session first if it is not needed" : ")"));
            }
        }
        if (acceptedKeys(original).isEmpty()) throw new ConflictException("Nothing is left to revoke: no question of this consent is answered with yes");
        ConsentSession originalSession = getSession(original.getSessionId());
        FormVersion version = formVersions.find(original.getFormVersionId())
                .orElseThrow(() -> new NotFoundException("Form version not found: " + original.getFormVersionId()));
        Instant now = clock.instant();
        ConsentSession session = new ConsentSession(ids.get(), version.getId(), originalSession.getPatientRef(), originalSession.getOrganizationRef(),
                originalSession.getPatientName(), originalSession.getInstitutionName(), now, now.plus(sessionTtl), consentId, originalSession.getPatientBirthDate(),
                originalSession.getGuardianCount());
        sessions.save(session);
        logger.info("Revocation session {} started for consent {}", session.getId(), consentId);
        return session;
    }

    public java.util.Optional<RevocationInfo> revocationInfo(ConsentSession s) {
        if (!s.isRevocation()) return java.util.Optional.empty();
        StoredConsent original = consents.find(s.getRevokesConsentId())
                .orElseThrow(() -> new NotFoundException("Consent not found: " + s.getRevokesConsentId()));
        return java.util.Optional.of(new RevocationInfo(original.getId(), original.getSignedAt(), acceptedKeys(original)));
    }

    private static List<String> acceptedKeys(StoredConsent c) {
        List<String> keys = new ArrayList<>();
        if (c.getSubmission() != null) c.getSubmission().getAnswers().forEach((k, a) -> { if (a == Answer.YES) keys.add(k); });
        return keys;
    }

    /** A revocation can only turn YES into NO, and must turn at least one. */
    private void checkRevocation(RevocationInfo info, TabletSubmission submission) {
        List<SubmissionProblem> problems = new ArrayList<>();
        int changed = 0;
        for (var e : submission.getAnswers().entrySet()) {
            boolean wasYes = info.acceptedModuleKeys().contains(e.getKey());
            if (wasYes && e.getValue() == Answer.NO) changed++;
            if (!wasYes && e.getValue() == Answer.YES) {
                problems.add(new SubmissionProblem(SubmissionProblem.Code.REVOCATION_GRANTS_NEW_CONSENT, e.getKey(),
                        "A revocation cannot give a consent that was not given before"));
            }
        }
        if (changed == 0) {
            problems.add(new SubmissionProblem(SubmissionProblem.Code.REVOCATION_CHANGES_NOTHING, null, "Nothing is revoked: choose at least one consent to withdraw"));
        }
        if (!problems.isEmpty()) throw new SubmissionRejectedException(problems);
    }

    /** Where a session stands for the staff list. */
    public enum SessionState { OPEN, EXPIRED, SUBMITTED, CANCELLED }

    public SessionState stateOf(ConsentSession s) {
        return switch (s.getStatus()) {
            case SUBMITTED -> SessionState.SUBMITTED;
            case CANCELLED -> SessionState.CANCELLED;
            case OPEN -> s.isExpiredAt(clock.instant()) ? SessionState.EXPIRED : SessionState.OPEN;
        };
    }

    /** All sessions, newest first. */
    public List<ConsentSession> listSessions() {
        List<ConsentSession> all = new ArrayList<>(sessions.findAll());
        all.sort((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()));
        return all;
    }

    /**
     * Staff cancel a session the patient has not submitted. Cancelling twice is fine.
     * @throws ConflictException the patient has already submitted
     */
    public ConsentSession cancel(String sessionId) {
        ConsentSession s = getSession(sessionId);
        if (consents.findBySession(sessionId).isPresent() || s.getStatus() == SessionStatus.SUBMITTED) {
            throw new ConflictException("Session already submitted, it cannot be cancelled: " + sessionId);
        }
        s.setStatus(SessionStatus.CANCELLED);
        sessions.save(s);
        logger.info("Session {} cancelled", sessionId);
        return s;
    }

    public String templateKeyOf(ConsentSession s) {
        return formVersions.find(s.getFormVersionId()).map(FormVersion::getTemplateKey).orElse(null);
    }

    public java.util.Optional<String> consentIdOf(ConsentSession s) {
        return consents.findBySession(s.getId()).map(StoredConsent::getId);
    }

    public StoredConsent getConsent(String consentId) {
        return consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
    }

    // ---- internals ----

    private StoredConsent buildStoredConsent(ConsentSession session, FormVersion version,
                                             TabletSubmission submission, ConsentRequest request) {
        ConsentStatus status;
        String json = null;
        String hash = null;
        String narrative = null;
        List<String> messages = new ArrayList<>();
        try {
            AssembledConsent assembled = runtime.assemble(version, request);
            json = assembled.getConsentJson();
            hash = assembled.getTextHash();
            narrative = assembled.getNarrativeHtml();
            messages.addAll(assembled.getMessages());
            status = assembled.isValid() ? ConsentStatus.READY : ConsentStatus.FAILED_VALIDATION;
        } catch (RuntimeException e) {
            // The patient has signed. Keep the submission and flag it instead of failing the request.
            logger.error("Building the Consent failed for session {}", session.getId(), e);
            messages.add(e.getClass().getSimpleName() + ": " + e.getMessage());
            status = ConsentStatus.FAILED_BUILD;
        }
        return new StoredConsent(ids.get(), session.getId(), version.getId(), submission.getIdempotencyKey(),
                status, json, hash, messages, submission, submission.getSignedAt(), clock.instant(), narrative, null);
    }

    private SubmissionOutcome resolveExisting(StoredConsent existing, TabletSubmission submission) {
        if (existing.getIdempotencyKey().equals(submission.getIdempotencyKey())) {
            return new SubmissionOutcome(existing, true);
        }
        throw new ConflictException("Session already has a submission: " + existing.getSessionId());
    }

    private FormVersion formVersionOf(ConsentSession session) {
        return formVersions.find(session.getFormVersionId())
                .orElseThrow(() -> new NotFoundException("Form version not found: " + session.getFormVersionId()));
    }

    private static SessionContext contextOf(ConsentSession s) {
        return new SessionContext(s.getPatientRef(), s.getOrganizationRef())
                .patientName(s.getPatientName())
                .institutionName(s.getInstitutionName())
                .guardianCount(s.getGuardianCount());
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
}
