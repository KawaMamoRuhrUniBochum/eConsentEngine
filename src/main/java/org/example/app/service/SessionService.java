package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.SessionStore;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.SessionContext;
import org.example.consent.submission.SubmissionMapper;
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
        if (isBlank(patientRef)) throw new IllegalArgumentException("patientRef is required");
        if (isBlank(organizationRef)) throw new IllegalArgumentException("organizationRef is required");
        FormVersion version = formVersions.find(formVersionId)
                .orElseThrow(() -> new NotFoundException("Form version not found: " + formVersionId));
        if (!version.isActive()) {
            throw new ConflictException("Form version is not active: " + formVersionId);
        }
        Instant now = clock.instant();
        ConsentSession session = new ConsentSession(ids.get(), version.getId(), patientRef, organizationRef,
                patientName, institutionName, now, now.plus(sessionTtl));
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
    public SubmissionOutcome submit(String sessionId, TabletSubmission submission) {
        if (submission == null || isBlank(submission.getIdempotencyKey())) {
            throw new IllegalArgumentException("idempotencyKey is required");
        }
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
        ConsentRequest request = mapper.toRequest(form, context, submission); // throws SubmissionRejectedException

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
                .institutionName(s.getInstitutionName());
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
}
