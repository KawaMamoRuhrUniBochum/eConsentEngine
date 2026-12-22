package org.example.app.delivery;

import org.example.app.domain.ConsentPdf;
import org.example.app.domain.ConsentSession;
import org.example.app.domain.Countersignature;
import org.example.app.domain.FormVersion;
import org.example.app.domain.StoredConsent;
import org.example.app.domain.WorkflowState;
import org.example.app.service.ConflictException;
import org.example.app.service.ConsentPdfService;
import org.example.app.service.NotFoundException;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.SessionStore;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SignaturePayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Phase C: sends every COMPLETE consent (patient and informing person signed, PDF made) to the configured target, in the background.
 * Each consent is sent once; a failure that may pass (network, server error) is retried with growing waits, anything else waits for an admin.
 * With no target configured nothing is queued.
 */
public class DeliveryService {

    private static final Logger logger = LoggerFactory.getLogger(DeliveryService.class);

    /** A record with the patient and form it belongs to, for the admin page. */
    public record View(DeliveryRecord record, String patientRef, String patientName, String templateKey) { }

    public record Counts(int pending, int sent, int failed) { }

    private final DeliveryTarget target; // null: delivery is off
    private final DeliveryStore store;
    private final ConsentStore consents;
    private final SessionStore sessions;
    private final FormVersionStore formVersions;
    private final ConsentPdfService pdfs;
    private final DeliveryConfig config;
    private final Clock clock;
    private final ReentrantLock work = new ReentrantLock();
    private ScheduledExecutorService executor;

    public DeliveryService(DeliveryTarget target, DeliveryStore store, ConsentStore consents, SessionStore sessions,
                           FormVersionStore formVersions, ConsentPdfService pdfs, DeliveryConfig config, Clock clock) {
        this.target = target;
        this.store = store;
        this.consents = consents;
        this.sessions = sessions;
        this.formVersions = formVersions;
        this.pdfs = pdfs;
        this.config = config;
        this.clock = clock;
    }

    public boolean enabled() { return target != null; }
    public String targetName() { return target == null ? "none" : target.name(); }
    public String describe() { return target == null ? "Zustellung ausgeschaltet" : target.describe(); }

    // ---- background worker ----

    public synchronized void start() {
        if (target == null || executor != null) return;
        executor = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "delivery-worker"); t.setDaemon(true); return t; });
        executor.scheduleWithFixedDelay(() -> {
            try { runDue(); } catch (RuntimeException e) { logger.error("Delivery cycle failed", e); }
        }, 2, config.pollInterval().toSeconds(), TimeUnit.SECONDS);
        logger.info("Delivery to {} started, polling every {} s", target.describe(), config.pollInterval().toSeconds());
    }

    public synchronized void stop() {
        if (executor != null) { executor.shutdownNow(); executor = null; }
    }

    // ---- one cycle ----

    /** Queues new complete consents and tries every record that is due. Returns the number of attempts made. */
    public int runDue() {
        if (target == null) return 0;
        work.lock();
        try {
            enqueueMissing();
            Instant now = clock.instant();
            int attempts = 0;
            for (DeliveryRecord r : store.findAll()) {
                if (!r.getTarget().equals(target.name()) || r.getStatus() != DeliveryStatus.PENDING) continue;
                Instant next = r.getNextAttemptAt();
                if (next != null && next.isAfter(now)) continue;
                if (waitsForWithdrawnConsent(r)) continue;
                attempt(r);
                attempts++;
            }
            return attempts;
        } finally {
            work.unlock();
        }
    }

    /** Creates a record for every complete consent that has none. */
    public void enqueueMissing() {
        if (target == null) return;
        for (StoredConsent c : consents.findAll()) {
            if (c.getWorkflowState() == WorkflowState.COMPLETE) {
                store.putIfAbsent(new DeliveryRecord(c.getId(), target.name(), clock.instant()));
            }
        }
    }

    /** A Widerruf is sent only after the consent it withdraws was sent (otherwise the target would see the old consent last). */
    private boolean waitsForWithdrawnConsent(DeliveryRecord r) {
        StoredConsent c = consents.find(r.getConsentId()).orElse(null);
        ConsentSession s = c == null ? null : sessions.find(c.getSessionId()).orElse(null);
        if (s == null || !s.isRevocation()) return false;
        DeliveryRecord before = store.find(s.getRevokesConsentId(), target.name()).orElse(null);
        return before != null && before.getStatus() != DeliveryStatus.SENT;
    }

    private void attempt(DeliveryRecord r) {
        Instant now = clock.instant();
        try {
            StoredConsent c = consents.find(r.getConsentId()).orElseThrow(() -> new DeliveryException("The consent no longer exists", false));
            DeliveryPayload payload = payloadOf(c);
            String ref = target.deliver(payload);
            r.sent(now, ref);
            store.save(r);
            logger.info("Consent {} delivered to {} ({})", r.getConsentId(), target.name(), ref);
        } catch (DeliveryException e) {
            boolean again = e.isRetryable() && r.getAttempts() + 1 < config.maxAttempts();
            r.failedAttempt(now, e.getMessage(), again ? now.plus(backoff(r.getAttempts() + 1)) : null);
            store.save(r);
            logger.warn("Delivery of consent {} to {} failed (attempt {}{}): {}", r.getConsentId(), target.name(), r.getAttempts(),
                    again ? ", will retry" : ", given up", e.getMessage());
        } catch (RuntimeException e) {
            r.failedAttempt(now, "Unexpected error: " + e, null);
            store.save(r);
            logger.error("Delivery of consent {} failed unexpectedly", r.getConsentId(), e);
        }
    }

    public Duration backoff(int attemptsSoFar) {
        long factor = 1L << Math.min(20, Math.max(0, attemptsSoFar - 1));
        Duration d = config.backoffBase().multipliedBy(factor);
        return d.compareTo(config.backoffMax()) > 0 ? config.backoffMax() : d;
    }

    // ---- what the admin can do ----

    /** Puts a failed record back in the queue with fresh attempts. A sent consent is not sent again. */
    public View retry(String consentId) {
        requireEnabled();
        DeliveryRecord r = store.find(consentId, target.name()).orElse(null);
        if (r == null) {
            StoredConsent c = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
            if (c.getWorkflowState() != WorkflowState.COMPLETE) throw new ConflictException("Only complete consents are delivered (state " + c.getWorkflowState() + ")");
            r = store.putIfAbsent(new DeliveryRecord(consentId, target.name(), clock.instant()));
        }
        if (r.getStatus() == DeliveryStatus.SENT) throw new ConflictException("This consent was already delivered");
        r.reset(clock.instant());
        store.save(r);
        return viewOf(r);
    }

    /** Asks the target whether it answers. @throws DeliveryException with the reason */
    public String testConnection() throws DeliveryException {
        requireEnabled();
        return target.ping();
    }

    /** Advice for staff: does the target already hold a consent of this patient for this template? null: switched off or not supported. */
    public ExistingConsent existingConsent(String patientRef, String templateKey) throws DeliveryException {
        return target == null ? null : target.existingConsent(patientRef, templateKey);
    }

    /** Policy key -> current gICS status (withdrawals included). null: switched off or not supported. */
    public java.util.Map<String, String> currentPolicyStates(String patientRef, String templateKey) throws DeliveryException {
        return target == null ? null : target.currentPolicyStates(patientRef, templateKey);
    }

    public List<View> list() {
        if (target == null) return List.of();
        List<View> out = new ArrayList<>();
        for (DeliveryRecord r : store.findAll()) if (r.getTarget().equals(target.name())) out.add(viewOf(r));
        out.sort(Comparator.comparing((View v) -> v.record().getCreatedAt()).reversed());
        return out;
    }

    public Counts counts() {
        int p = 0, s = 0, f = 0;
        if (target != null) {
            for (DeliveryRecord r : store.findAll()) {
                if (!r.getTarget().equals(target.name())) continue;
                switch (r.getStatus()) { case PENDING -> p++; case SENT -> s++; case FAILED -> f++; }
            }
        }
        return new Counts(p, s, f);
    }

    private void requireEnabled() {
        if (target == null) throw new ConflictException("Delivery is switched off (econsent.delivery.target=none)");
    }

    private View viewOf(DeliveryRecord r) {
        StoredConsent c = consents.find(r.getConsentId()).orElse(null);
        ConsentSession s = c == null ? null : sessions.find(c.getSessionId()).orElse(null);
        String key = c == null ? null : formVersions.find(c.getFormVersionId()).map(FormVersion::getTemplateKey).orElse(null);
        return new View(r, s == null ? null : s.getPatientRef(), s == null ? null : s.getPatientName(), key);
    }

    // ---- payload ----

    DeliveryPayload payloadOf(StoredConsent c) throws DeliveryException {
        if (c.getWorkflowState() != WorkflowState.COMPLETE) throw new DeliveryException("The consent is not complete (" + c.getWorkflowState() + ")", false);
        ConsentSession s = sessions.find(c.getSessionId()).orElseThrow(() -> new DeliveryException("The session of the consent no longer exists", false));
        FormVersion v = formVersions.find(c.getFormVersionId()).orElseThrow(() -> new DeliveryException("The form version no longer exists", false));
        ConsentPdf pdf = pdfs.find(c.getId()).orElse(null);
        if (pdf == null) {
            try { pdf = pdfs.ensure(c.getId()); }
            catch (RuntimeException e) { throw new DeliveryException("The PDF is not available yet: " + e.getMessage(), true, e); }
        }
        Map<String, Boolean> answers = new LinkedHashMap<>();
        c.getSubmission().getAnswers().forEach((k, a) -> { if (a == Answer.YES || a == Answer.NO) answers.put(k, a == Answer.YES); });
        SignaturePayload ps = c.getSubmission().getSignature();
        Countersignature cs = c.getCountersignature();
        String revokesId = s.getRevokesConsentId();
        StoredConsent revoked = revokesId == null ? null : consents.find(revokesId).orElse(null);
        String revokedJson = revoked == null ? null : revoked.getConsentJson();
        java.util.List<String> withdrawn = new java.util.ArrayList<>();
        if (revoked != null && revoked.getSubmission() != null) {
            revoked.getSubmission().getAnswers().forEach((k, a) -> { if (a == Answer.YES && !Boolean.TRUE.equals(answers.get(k))) withdrawn.add(k); });
        }
        // a form signed by legal representatives: the signatures are theirs, the patient did not sign
        java.util.List<DeliveryPayload.GuardianSignature> guardians = new java.util.ArrayList<>();
        if (s.getGuardianCount() != null) {
            SignaturePayload g1 = ps, g2 = c.getSubmission().getSecondSignature();
            if (g1 != null) guardians.add(new DeliveryPayload.GuardianSignature(1, g1.getSignerName(), g1.getImageBase64(), c.getSignedAt()));
            if (g2 != null) guardians.add(new DeliveryPayload.GuardianSignature(2, g2.getSignerName(), g2.getImageBase64(), c.getSignedAt()));
            ps = null;
        }
        return new DeliveryPayload(c.getId(), v.getTemplateKey(), s.getPatientRef(), s.getPatientName(), s.getInstitutionName(),
                c.getConsentJson(), c.getSignedAt(), answers,
                ps == null ? null : ps.getImageBase64(), ps == null ? null : ps.getSignerName(),
                cs.getSignerName(), cs.getFunction(), cs.getSignedAt(), Base64.getEncoder().encodeToString(cs.getImageData()),
                pdf.getBytes(), pdf.getSha256(), pdf.isSealed(),
                TemplateModules.of(v.getTemplateJson(), v.getTemplateKey()), revokesId, revokedJson,
                revoked == null ? null : revoked.getSignedAt(), withdrawn, TemplateModules.policiesByModule(v.getTemplateJson()), guardians,
                guardians.isEmpty() ? java.util.List.of() : TemplateModules.freeTexts(v.getTemplateJson(), v.getTemplateKey()));
    }
}
