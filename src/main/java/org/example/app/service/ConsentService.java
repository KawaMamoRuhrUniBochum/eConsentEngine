package org.example.app.service;

import org.example.app.domain.ConsentSession;
import org.example.app.domain.Countersignature;
import org.example.app.domain.FormVersion;
import org.example.app.domain.StoredConsent;
import org.example.app.domain.WorkflowState;
import org.example.app.domain.ConsentStatus;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.SessionStore;
import org.example.consent.submission.SubmissionProblem;
import org.example.consent.submission.SubmissionProblem.Code;
import org.example.consent.submission.SubmissionRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What staff do with consents that already exist: list and find them, read one, and let the person who
 * explained the consent countersign it. A consent is complete (and only then meant for delivery) when
 * the patient and that person have both signed.
 */
public class ConsentService {

    private static final Logger logger = LoggerFactory.getLogger(ConsentService.class);
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);
    static final int MAX_NAME = 200;
    static final int MAX_FUNCTION = 100;
    static final int MAX_LIMIT = 1000;

    /** A consent with the session (patient, institution) and form it belongs to. */
    public record ConsentView(StoredConsent consent, ConsentSession session, String templateKey,
                              /** Session that revokes this consent (not cancelled), or null. */ String revocationSessionId,
                              /** The consent of that session, once the patient has signed, else null. */ String revocationConsentId) {
        public ConsentView(StoredConsent consent, ConsentSession session, String templateKey) { this(consent, session, templateKey, null, null); }

        /** The consent this one withdraws (it is a revocation), or null. */
        public String revokesConsentId() { return session == null ? null : session.getRevokesConsentId(); }
    }

    public record CountersignCommand(String idempotencyKey, String signerName, String function,
                                     String format, String imageBase64, Instant signedAt) { }

    public record CountersignOutcome(StoredConsent consent, boolean replay) { }

    private final ConsentStore consents;
    private final SessionStore sessions;
    private final FormVersionStore formVersions;
    private final Clock clock;

    private final ConsentPdfService pdfs;

    public ConsentService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions, Clock clock) {
        this(consents, sessions, formVersions, clock, null);
    }

    /** @param pdfs creates the PDF once a consent is complete; null for none */
    public ConsentService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions, Clock clock,
                          ConsentPdfService pdfs) {
        this.consents = consents;
        this.sessions = sessions;
        this.formVersions = formVersions;
        this.clock = clock;
        this.pdfs = pdfs;
    }

    /**
     * Newest first.
     * @param state only this state, or null for all
     * @param query part of the patient reference, patient name or consent id (case-insensitive), or null
     * @param limit at most this many (1 to 1000)
     */
    public List<ConsentView> list(WorkflowState state, String query, int limit) {
        int max = Math.max(1, Math.min(limit, MAX_LIMIT));
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Map<String, String> keys = new HashMap<>();
        List<ConsentView> out = new ArrayList<>();
        Map<String, ConsentSession> revoking = revokingSessions();
        for (StoredConsent c : consents.findAll()) {
            if (state != null && c.getWorkflowState() != state) continue;
            ConsentSession s = sessions.find(c.getSessionId()).orElse(null);
            if (!q.isEmpty() && !matches(c, s, q)) continue;
            out.add(withRevocation(new ConsentView(c, s, keys.computeIfAbsent(c.getFormVersionId(), this::templateKeyOf)), revoking));
        }
        out.sort(Comparator.comparing((ConsentView v) -> v.consent().getCreatedAt()).reversed());
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    public ConsentView get(String consentId) {
        StoredConsent c = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
        return withRevocation(view(c), revokingSessions());
    }

    /**
     * The informing person signs. Repeating the call with the same idempotency key returns the stored result.
     *
     * @throws SubmissionRejectedException the data is not acceptable (nothing is stored)
     * @throws ConflictException the consent is not READY, or someone else already countersigned
     */
    public CountersignOutcome countersign(String consentId, CountersignCommand cmd) {
        if (cmd == null || isBlank(cmd.idempotencyKey())) throw new IllegalArgumentException("idempotencyKey is required");
        StoredConsent c = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));

        Countersignature existing = c.getCountersignature();
        if (existing != null) return resolveExisting(c, existing, cmd);
        if (c.getStatus() != ConsentStatus.READY) {
            throw new ConflictException("Only a consent that was built and validated can be countersigned (status "
                    + c.getStatus() + ")");
        }

        List<SubmissionProblem> problems = new ArrayList<>();
        byte[] image = check(cmd, c, problems);
        if (!problems.isEmpty()) throw new SubmissionRejectedException(problems);

        Countersignature cs = new Countersignature(cmd.idempotencyKey(), cmd.signerName().trim(), cmd.function().trim(),
                cmd.format().trim(), image, cmd.signedAt(), clock.instant());
        StoredConsent after = consents.attachCountersignature(consentId, cs)
                .orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
        if (after.getCountersignature() != cs) return resolveExisting(after, after.getCountersignature(), cmd); // lost a race
        logger.info("Consent {} countersigned by {} ({})", consentId, cs.getSignerName(), cs.getFunction());
        if (pdfs != null) pdfs.tryEnsure(consentId); // the countersignature is saved even if the PDF fails
        return new CountersignOutcome(after, false);
    }

    // ---- internals ----

    private byte[] check(CountersignCommand cmd, StoredConsent c, List<SubmissionProblem> problems) {
        if (isBlank(cmd.signerName())) problems.add(p(Code.SIGNER_NAME_MISSING, "The name of the informing person is empty"));
        else if (cmd.signerName().trim().length() > MAX_NAME) throw new IllegalArgumentException("The name is longer than " + MAX_NAME + " characters");
        if (isBlank(cmd.function())) problems.add(p(Code.SIGNER_FUNCTION_MISSING, "The function of the informing person is empty"));
        else if (cmd.function().trim().length() > MAX_FUNCTION) throw new IllegalArgumentException("The function is longer than " + MAX_FUNCTION + " characters");
        if (isBlank(cmd.format())) problems.add(p(Code.SIGNATURE_FORMAT_MISSING, "The signature format is empty"));

        byte[] image = null;
        if (isBlank(cmd.imageBase64())) {
            problems.add(p(Code.SIGNATURE_IMAGE_INVALID, "The signature image is empty"));
        } else {
            try {
                image = Base64.getDecoder().decode(cmd.imageBase64().trim());
                if (image.length == 0) problems.add(p(Code.SIGNATURE_IMAGE_INVALID, "The signature image is empty"));
            } catch (IllegalArgumentException e) {
                problems.add(p(Code.SIGNATURE_IMAGE_INVALID, "The signature image is not valid Base64"));
            }
        }

        if (cmd.signedAt() == null) {
            problems.add(p(Code.SIGNED_AT_MISSING, "The signing time is missing"));
        } else {
            if (cmd.signedAt().isAfter(clock.instant().plus(CLOCK_TOLERANCE))) {
                problems.add(p(Code.SIGNED_AT_IN_FUTURE, "The signing time is in the future"));
            }
            if (c.getSignedAt() != null && cmd.signedAt().isBefore(c.getSignedAt().minus(CLOCK_TOLERANCE))) {
                problems.add(p(Code.SIGNED_BEFORE_PATIENT, "The countersignature is dated before the patient's signature"));
            }
        }
        return image;
    }

    private CountersignOutcome resolveExisting(StoredConsent c, Countersignature existing, CountersignCommand cmd) {
        if (existing.getIdempotencyKey().equals(cmd.idempotencyKey())) return new CountersignOutcome(c, true);
        throw new ConflictException("Consent was already countersigned: " + c.getId());
    }

    /** original consent id -> the session that withdraws it (cancelled sessions do not count). */
    private Map<String, ConsentSession> revokingSessions() {
        Map<String, ConsentSession> m = new HashMap<>();
        for (ConsentSession s : sessions.findAll()) {
            if (s.getRevokesConsentId() != null && s.getStatus() != org.example.app.domain.SessionStatus.CANCELLED) m.put(s.getRevokesConsentId(), s);
        }
        return m;
    }

    private ConsentView withRevocation(ConsentView v, Map<String, ConsentSession> revoking) {
        ConsentSession r = revoking.get(v.consent().getId());
        if (r == null) return v;
        String consentId = consents.findBySession(r.getId()).map(StoredConsent::getId).orElse(null);
        return new ConsentView(v.consent(), v.session(), v.templateKey(), r.getId(), consentId);
    }

    private ConsentView view(StoredConsent c) {
        return new ConsentView(c, sessions.find(c.getSessionId()).orElse(null), templateKeyOf(c.getFormVersionId()));
    }

    private String templateKeyOf(String formVersionId) {
        return formVersions.find(formVersionId).map(FormVersion::getTemplateKey).orElse(null);
    }

    private static boolean matches(StoredConsent c, ConsentSession s, String q) {
        if (c.getId().toLowerCase(Locale.ROOT).contains(q)) return true;
        if (s == null) return false;
        return contains(s.getPatientRef(), q) || contains(s.getPatientName(), q);
    }

    private static boolean contains(String text, String q) { return text != null && text.toLowerCase(Locale.ROOT).contains(q); }
    private static SubmissionProblem p(Code code, String message) { return new SubmissionProblem(code, null, message); }
    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
}
