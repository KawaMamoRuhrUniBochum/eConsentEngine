package org.example.app.service;

import org.example.app.delivery.*;
import org.example.app.domain.*;
import org.example.app.pdf.seal.NoPdfSealer;
import org.example.app.store.*;
import org.example.consent.submission.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DeliveryService: queue, retries, admin actions (fake target)")
class DeliveryServiceTest {

    private static final String MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});

    /** Answers from a script: each entry is null (success) or an exception to throw. When the script is empty it succeeds. */
    static class FakeTarget implements DeliveryTarget {
        final Deque<DeliveryException> script = new ArrayDeque<>();
        final List<DeliveryPayload> sent = new ArrayList<>();
        final AtomicInteger calls = new AtomicInteger();
        @Override public String name() { return "fake"; }
        @Override public String describe() { return "Fake target"; }
        @Override public String deliver(DeliveryPayload p) throws DeliveryException {
            calls.incrementAndGet();
            DeliveryException e = script.poll();
            if (e != null) throw e;
            sent.add(p);
            return "ref-" + p.consentId();
        }
        @Override public String ping() throws DeliveryException {
            DeliveryException e = script.poll();
            if (e != null) throw e;
            return "pong";
        }
    }

    private final ConsentPdfServiceTest.TestClock clock = new ConsentPdfServiceTest.TestClock();
    private final ConsentPdfServiceTest.FakeRuntime runtime = new ConsentPdfServiceTest.FakeRuntime();
    private final ConsentPdfServiceTest.FakeRenderer renderer = new ConsentPdfServiceTest.FakeRenderer();
    private final FormVersionStore formStore = new InMemoryFormVersionStore();
    private final SessionStore sessionStore = new InMemorySessionStore();
    private final ConsentStore consentStore = new InMemoryConsentStore();
    private final PdfStore pdfStore = new InMemoryPdfStore();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService formService = new FormVersionService(formStore, clock, () -> "id-" + ids.incrementAndGet());
    private final SessionService sessions = new SessionService(formStore, sessionStore, consentStore, runtime,
            new SubmissionMapper(clock), clock, () -> "id-" + ids.incrementAndGet(), Duration.ofMinutes(60));
    private final FormVersion version = formService.register("D;T;1", "t.json", "p.json");
    private final ConsentPdfService pdfs = new ConsentPdfService(consentStore, sessionStore, formStore, runtime, pdfStore, renderer, new NoPdfSealer(), clock);
    private final ConsentService consents = new ConsentService(consentStore, sessionStore, formStore, clock, pdfs);
    private final FakeTarget target = new FakeTarget();
    private final DeliveryConfig config = new DeliveryConfig(Duration.ofSeconds(10), 3, Duration.ofSeconds(30), Duration.ofMinutes(2));

    private DeliveryService service(DeliveryTarget t) {
        return new DeliveryService(t, new InMemoryDeliveryStore(), consentStore, sessionStore, formStore, pdfs, config, clock);
    }

    private StoredConsent submit(String ref, String name) {
        ConsentSession s = sessions.start(version.getId(), ref, "Organization/1", name, "Klinik Testhausen");
        TabletSubmission t = new TabletSubmission();
        t.setIdempotencyKey("k-" + s.getId());
        t.getAnswers().put(MUST, Answer.YES);
        t.getAnswers().put(OPT, Answer.NO);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName(name);
        sp.setFormat("image/png");
        sp.setImageBase64(PNG);
        t.setSignature(sp);
        t.setSignedAt(clock.now.minusSeconds(30));
        return sessions.submit(s.getId(), t).consent();
    }

    private StoredConsent complete(String ref, String name) {
        StoredConsent c = submit(ref, name);
        consents.countersign(c.getId(), new ConsentService.CountersignCommand("cs-" + c.getId(), "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
        return c;
    }

    private static DeliveryException transientFailure() { return new DeliveryException("server down", true); }

    @Test
    @DisplayName("with no target nothing is queued, and the admin actions say so")
    void off() {
        DeliveryService d = service(null);
        complete("Patient/1", "Max");
        assertFalse(d.enabled());
        assertEquals("none", d.targetName());
        assertEquals(0, d.runDue());
        assertTrue(d.list().isEmpty());
        assertEquals(0, d.counts().pending());
        assertThrows(ConflictException.class, () -> d.retry("x"));
        assertThrows(ConflictException.class, d::testConnection);
    }

    @Test
    @DisplayName("only complete consents are queued; the payload carries answers, both signatures, template, patient and the PDF")
    void deliversComplete() {
        DeliveryService d = service(target);
        submit("Patient/open", "Offen"); // not countersigned
        StoredConsent c = complete("Patient/psn_1", "Max Mustermann");
        assertEquals(1, d.runDue());
        assertEquals(1, target.sent.size());
        DeliveryPayload p = target.sent.get(0);
        assertEquals(c.getId(), p.consentId());
        assertEquals("D;T;1", p.templateKey());
        assertEquals("Patient/psn_1", p.patientRef());
        assertEquals("Klinik Testhausen", p.institutionName());
        assertEquals(Map.of(MUST, true, OPT, false), p.answers());
        assertEquals(PNG, p.patientSignatureBase64());
        assertEquals(PNG, p.countersignatureBase64());
        assertEquals("Dr. Anna Beispiel", p.countersignerName());
        assertEquals("Ärztin", p.countersignerFunction());
        assertEquals(ConsentPdfService.sha256(p.pdf()), p.pdfSha256());
        assertEquals(pdfs.find(c.getId()).orElseThrow().getSha256(), p.pdfSha256());
        DeliveryService.View v = d.list().get(0);
        assertEquals(DeliveryStatus.SENT, v.record().getStatus());
        assertEquals("ref-" + c.getId(), v.record().getRemoteRef());
        assertEquals("Max Mustermann", v.patientName());
        assertEquals(new DeliveryService.Counts(0, 1, 0), d.counts());
    }

    @Test
    @DisplayName("a delivered consent is never sent again; new ones are picked up in the next cycle")
    void onlyOnce() {
        DeliveryService d = service(target);
        complete("Patient/1", "A");
        d.runDue();
        assertEquals(0, d.runDue());
        complete("Patient/2", "B");
        assertEquals(1, d.runDue());
        assertEquals(2, target.calls.get());
    }

    @Test
    @DisplayName("a passing failure is retried after a growing wait, not earlier")
    void retriesWithBackoff() {
        DeliveryService d = service(target);
        complete("Patient/1", "A");
        target.script.add(transientFailure());
        target.script.add(transientFailure());
        assertEquals(1, d.runDue());
        DeliveryRecord r = d.list().get(0).record();
        assertEquals(DeliveryStatus.PENDING, r.getStatus());
        assertEquals("server down", r.getLastError());
        assertEquals(clock.now.plusSeconds(30), r.getNextAttemptAt());
        assertEquals(0, d.runDue(), "not due yet");
        clock.now = clock.now.plusSeconds(31);
        assertEquals(1, d.runDue());
        assertEquals(clock.now.plusSeconds(60), r.getNextAttemptAt(), "the wait doubles");
        clock.now = clock.now.plusSeconds(61);
        assertEquals(1, d.runDue());
        assertEquals(DeliveryStatus.SENT, r.getStatus());
        assertNull(r.getLastError());
        assertEquals(3, r.getAttempts());
    }

    @Test
    @DisplayName("too many failed attempts end as FAILED with the last error")
    void givesUp() {
        DeliveryService d = service(target);
        complete("Patient/1", "A");
        for (int i = 0; i < 3; i++) target.script.add(new DeliveryException("still down " + i, true));
        for (int i = 0; i < 3; i++) { d.runDue(); clock.now = clock.now.plus(Duration.ofHours(1)); }
        DeliveryRecord r = d.list().get(0).record();
        assertEquals(DeliveryStatus.FAILED, r.getStatus());
        assertEquals("still down 2", r.getLastError());
        assertNull(r.getNextAttemptAt());
        assertEquals(0, d.runDue(), "failed records wait for an admin");
        assertEquals(new DeliveryService.Counts(0, 0, 1), d.counts());
    }

    @Test
    @DisplayName("a failure that cannot pass is FAILED at once")
    void nonRetryable() {
        DeliveryService d = service(target);
        complete("Patient/1", "A");
        target.script.add(new DeliveryException("gICS refused: unknown template", false));
        d.runDue();
        DeliveryRecord r = d.list().get(0).record();
        assertEquals(DeliveryStatus.FAILED, r.getStatus());
        assertEquals(1, r.getAttempts());
        assertTrue(r.getLastError().contains("unknown template"));
    }

    @Test
    @DisplayName("retry puts a failed delivery back with fresh attempts; sent ones and unknown ones are refused")
    void retryAction() {
        DeliveryService d = service(target);
        StoredConsent c = complete("Patient/1", "A");
        target.script.add(new DeliveryException("refused", false));
        d.runDue();
        assertEquals(DeliveryStatus.FAILED, d.list().get(0).record().getStatus());

        d.retry(c.getId());
        assertEquals(DeliveryStatus.PENDING, d.list().get(0).record().getStatus());
        assertEquals(0, d.list().get(0).record().getAttempts());
        d.runDue();
        assertEquals(DeliveryStatus.SENT, d.list().get(0).record().getStatus());
        assertThrows(ConflictException.class, () -> d.retry(c.getId()));
        assertThrows(NotFoundException.class, () -> d.retry("nope"));
        StoredConsent open = submit("Patient/open", "Offen");
        assertThrows(ConflictException.class, () -> d.retry(open.getId()));
    }

    @Test
    @DisplayName("when the PDF cannot be made the delivery waits and tries again")
    void pdfProblem() {
        DeliveryService d = service(target);
        StoredConsent c = complete("Patient/1", "A");
        // simulate a PDF that was never stored and a renderer that fails
        PdfStore empty = new InMemoryPdfStore();
        renderer.fail = true;
        ConsentPdfService noPdf = new ConsentPdfService(consentStore, sessionStore, formStore, runtime, empty, renderer, new NoPdfSealer(), clock);
        DeliveryService d2 = new DeliveryService(target, new InMemoryDeliveryStore(), consentStore, sessionStore, formStore, noPdf, config, clock);
        assertEquals(1, d2.runDue());
        DeliveryRecord r = d2.list().get(0).record();
        assertEquals(DeliveryStatus.PENDING, r.getStatus());
        assertTrue(r.getLastError().contains("PDF"));
        assertEquals(0, target.calls.get(), "nothing is sent without the PDF");
        renderer.fail = false;
        clock.now = clock.now.plusSeconds(31);
        d2.runDue();
        assertEquals(DeliveryStatus.SENT, r.getStatus());
        assertNotNull(c);
        assertNotNull(d);
    }

    @Test
    @DisplayName("connection test passes the target's answer or its reason")
    void connectionTest() throws Exception {
        DeliveryService d = service(target);
        assertEquals("pong", d.testConnection());
        target.script.add(new DeliveryException("no route to host", true));
        assertEquals("no route to host", assertThrows(DeliveryException.class, d::testConnection).getMessage());
    }

    @Test
    @DisplayName("the wait doubles per attempt and stops at the maximum")
    void backoffCap() {
        DeliveryService d = service(target);
        assertEquals(Duration.ofSeconds(30), d.backoff(1));
        assertEquals(Duration.ofSeconds(60), d.backoff(2));
        assertEquals(Duration.ofSeconds(120), d.backoff(3));
        assertEquals(Duration.ofMinutes(2), d.backoff(10));
        assertEquals(Duration.ofMinutes(2), d.backoff(100));
    }

    @Test
    @DisplayName("worker settings are validated")
    void configValidation() {
        assertThrows(IllegalArgumentException.class, () -> new DeliveryConfig(Duration.ZERO, 3, Duration.ofSeconds(1), Duration.ofSeconds(2)));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryConfig(Duration.ofSeconds(1), 0, Duration.ofSeconds(1), Duration.ofSeconds(2)));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryConfig(Duration.ofSeconds(1), 3, Duration.ofSeconds(5), Duration.ofSeconds(2)));
        assertNotNull(DeliveryConfig.defaults());
    }
}
