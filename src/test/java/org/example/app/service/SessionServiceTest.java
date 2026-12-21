package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.store.*;
import org.example.consent.form.BlockType;
import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SessionService (in-memory stores, fake engine)")
class SessionServiceTest {

    private static final String INTRO = "D;Intro;1", MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final Instant T0 = Instant.parse("2026-12-15T10:00:00Z");

    /** A clock the test can move. */
    static class TestClock extends Clock {
        volatile Instant now = T0;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    /** Fake engine: counts calls and returns what the test says. */
    static class FakeRuntime implements FormRuntime {
        final AtomicInteger assembleCalls = new AtomicInteger();
        volatile AssembledConsent result = new AssembledConsent("{\"resourceType\":\"Consent\"}", "hash-1", true, List.of());
        volatile RuntimeException failure;
        volatile SessionContext lastContext;
        volatile ConsentRequest lastRequest;

        final FormDefinition form = new FormDefinition("D;T;1", "", "", List.of(
                new FormBlock(BlockType.INFO, INTRO, "Intro", "", "", false, 0),
                new FormBlock(BlockType.QUESTION, MUST, "Must", "", "", true, 1),
                new FormBlock(BlockType.QUESTION, OPT, "Opt", "", "", false, 2)));

        @Override public FormDefinition formFor(FormVersion v, SessionContext c) { lastContext = c; return form; }

        @Override public AssembledConsent assemble(FormVersion v, ConsentRequest r) {
            assembleCalls.incrementAndGet();
            lastRequest = r;
            if (failure != null) throw failure;
            return result;
        }
    }

    private final TestClock clock = new TestClock();
    private final FakeRuntime runtime = new FakeRuntime();
    private final FormVersionStore formStore = new InMemoryFormVersionStore();
    private final SessionStore sessionStore = new InMemorySessionStore();
    private final ConsentStore consentStore = new InMemoryConsentStore();
    private final AtomicInteger idCounter = new AtomicInteger();
    private final FormVersionService formService = new FormVersionService(formStore, clock, () -> "id-" + idCounter.incrementAndGet());
    private final SessionService service = new SessionService(formStore, sessionStore, consentStore, runtime,
            new SubmissionMapper(clock), clock, () -> "id-" + idCounter.incrementAndGet(), Duration.ofMinutes(60));

    private FormVersion version() { return formService.register("D;T;1", "t.json", "p.json"); }

    private ConsentSession session(FormVersion v) {
        return service.start(v.getId(), "Patient/1", "Organization/1", "Max Mustermann", "Klinik Testhausen");
    }

    private TabletSubmission submission(String key) {
        TabletSubmission s = new TabletSubmission();
        s.setIdempotencyKey(key);
        s.getAnswers().put(MUST, Answer.YES);
        s.getAnswers().put(OPT, Answer.NO);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Max Mustermann");
        sp.setFormat("png");
        sp.setImageBase64(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
        s.setSignature(sp);
        s.setSignedAt(clock.now.minusSeconds(20));
        return s;
    }

    // ---- start ----

    @Test
    @DisplayName("the birth date is kept with the session; an impossible one is refused; it is optional")
    void birthDate() {
        FormVersion v = version();
        ConsentSession s = service.start(v.getId(), "Patient/1", "Organization/1", "Max Mustermann", "Klinik", LocalDate.of(1980, 2, 29));
        assertEquals(LocalDate.of(1980, 2, 29), service.getSession(s.getId()).getPatientBirthDate());
        assertNull(service.start(v.getId(), "Patient/1", "Organization/1", "Max", "Klinik").getPatientBirthDate());
        FormVersion v2 = v;
        assertThrows(IllegalArgumentException.class, () -> service.start(v2.getId(), "Patient/1", "Organization/1", "Max", "Klinik", LocalDate.of(2027, 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> service.start(v2.getId(), "Patient/1", "Organization/1", "Max", "Klinik", LocalDate.of(1850, 1, 1)));
    }

    @Test
    @DisplayName("a session pins the form version and expires after the time to live")
    void startSession() {
        FormVersion v = version();
        ConsentSession s = session(v);
        assertEquals(v.getId(), s.getFormVersionId());
        assertEquals(SessionStatus.OPEN, s.getStatus());
        assertEquals(T0.plus(Duration.ofMinutes(60)), s.getExpiresAt());
        assertEquals("Patient/1", s.getPatientRef());
    }

    @Test
    @DisplayName("no session for an unknown or retired form version, or without a patient")
    void startRejected() {
        assertThrows(NotFoundException.class, () -> service.start("nope", "Patient/1", "Organization/1", null, null));
        FormVersion v = version();
        v.setStatus(FormVersionStatus.RETIRED);
        assertThrows(ConflictException.class, () -> service.start(v.getId(), "Patient/1", "Organization/1", null, null));
        FormVersion v2 = version();
        assertThrows(IllegalArgumentException.class, () -> service.start(v2.getId(), " ", "Organization/1", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.start(v2.getId(), "Patient/1", null, null, null));
    }

    @Test
    @DisplayName("a session keeps working after its form version is retired")
    void retiredVersionStillServesExistingSession() {
        FormVersion v = version();
        ConsentSession s = session(v);
        v.setStatus(FormVersionStatus.RETIRED);
        assertEquals(StoredConsentStatus.READY, StoredConsentStatus.of(service.submit(s.getId(), submission("k1")).consent()));
    }

    // ---- form ----

    @Test
    @DisplayName("the form is built with the institution name of the session")
    void formForSession() {
        ConsentSession s = session(version());
        FormDefinition f = service.getForm(s.getId());
        assertEquals(3, f.getBlocks().size());
        assertEquals("Klinik Testhausen", runtime.lastContext.getInstitutionName());
    }

    @Test
    @DisplayName("no form for an expired or a submitted session, or an unknown one")
    void formNotAvailable() {
        ConsentSession s = session(version());
        assertThrows(NotFoundException.class, () -> service.getForm("nope"));
        clock.now = T0.plus(Duration.ofMinutes(61));
        assertThrows(SessionExpiredException.class, () -> service.getForm(s.getId()));

        clock.now = T0;
        service.submit(s.getId(), submission("k1"));
        assertThrows(ConflictException.class, () -> service.getForm(s.getId()));
    }

    // ---- submit ----

    @Test
    @DisplayName("a valid submission is stored as READY and the session becomes SUBMITTED")
    void submitHappyPath() {
        ConsentSession s = session(version());
        SessionService.SubmissionOutcome o = service.submit(s.getId(), submission("k1"));
        assertFalse(o.replay());
        assertEquals(ConsentStatus.READY, o.consent().getStatus());
        assertEquals("hash-1", o.consent().getTextHash());
        assertNotNull(o.consent().getConsentJson());
        assertEquals(SessionStatus.SUBMITTED, service.getSession(s.getId()).getStatus());
        assertEquals(o.consent().getId(), service.getConsent(o.consent().getId()).getId());
    }

    @Test
    @DisplayName("the engine receives the patient, the decisions and the signing time")
    void engineReceivesRequest() {
        ConsentSession s = session(version());
        TabletSubmission sub = submission("k1");
        service.submit(s.getId(), sub);
        ConsentRequest r = runtime.lastRequest;
        assertEquals("Patient/1", r.getPatientId());
        assertTrue(r.isModuleAccepted(MUST));
        assertTrue(r.isModuleDeclined(OPT));
        assertEquals(Date.from(sub.getSignedAt()), r.getConsentDate());
    }

    @Test
    @DisplayName("the same key again returns the stored result and builds nothing new")
    void replay() {
        ConsentSession s = session(version());
        SessionService.SubmissionOutcome first = service.submit(s.getId(), submission("k1"));
        SessionService.SubmissionOutcome again = service.submit(s.getId(), submission("k1"));
        assertTrue(again.replay());
        assertEquals(first.consent().getId(), again.consent().getId());
        assertEquals(1, runtime.assembleCalls.get());
    }

    @Test
    @DisplayName("a retry after the session expired still gets the stored result")
    void replayAfterExpiry() {
        ConsentSession s = session(version());
        service.submit(s.getId(), submission("k1"));
        clock.now = T0.plus(Duration.ofHours(5));
        assertTrue(service.submit(s.getId(), submission("k1")).replay());
    }

    @Test
    @DisplayName("a different key for a session that has a submission is a conflict")
    void secondSubmissionConflicts() {
        ConsentSession s = session(version());
        StoredConsent first = service.submit(s.getId(), submission("k1")).consent();
        assertThrows(ConflictException.class, () -> service.submit(s.getId(), submission("k2")));
        assertEquals(first.getId(), service.getConsent(first.getId()).getId());
        assertEquals(1, runtime.assembleCalls.get());
    }

    @Test
    @DisplayName("a rejected submission keeps the session open and nothing is stored, a corrected retry works")
    void rejectedThenRetry() {
        ConsentSession s = session(version());
        TabletSubmission bad = submission("k1");
        bad.getAnswers().remove(OPT);
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class, () -> service.submit(s.getId(), bad));
        assertTrue(e.has(SubmissionProblem.Code.MISSING_ANSWER));
        assertEquals(SessionStatus.OPEN, service.getSession(s.getId()).getStatus());
        assertTrue(consentStore.findBySession(s.getId()).isEmpty());
        assertEquals(0, runtime.assembleCalls.get());

        assertEquals(ConsentStatus.READY, service.submit(s.getId(), submission("k2")).consent().getStatus());
    }

    @Test
    @DisplayName("an expired session accepts no new submission")
    void expired() {
        ConsentSession s = session(version());
        clock.now = T0.plus(Duration.ofMinutes(60)); // exactly at the end counts as expired
        assertThrows(SessionExpiredException.class, () -> service.submit(s.getId(), submission("k1")));
        assertTrue(consentStore.findBySession(s.getId()).isEmpty());
    }

    @Test
    @DisplayName("validation errors: the Consent is stored as FAILED_VALIDATION with the messages")
    void validationFailure() {
        runtime.result = new AssembledConsent("{\"resourceType\":\"Consent\"}", "h", false, List.of("ERROR Consent.category: bad"));
        ConsentSession s = session(version());
        StoredConsent c = service.submit(s.getId(), submission("k1")).consent();
        assertEquals(ConsentStatus.FAILED_VALIDATION, c.getStatus());
        assertEquals(List.of("ERROR Consent.category: bad"), c.getMessages());
        assertNotNull(c.getConsentJson());
        assertEquals(SessionStatus.SUBMITTED, service.getSession(s.getId()).getStatus());
    }

    @Test
    @DisplayName("the engine fails: the signed submission is kept as FAILED_BUILD, nothing is lost")
    void buildFailure() {
        runtime.failure = new IllegalStateException("No validity rule for policy code 1.2.3");
        ConsentSession s = session(version());
        TabletSubmission sub = submission("k1");
        StoredConsent c = service.submit(s.getId(), sub).consent();
        assertEquals(ConsentStatus.FAILED_BUILD, c.getStatus());
        assertNull(c.getConsentJson());
        assertTrue(c.getMessages().get(0).contains("No validity rule"));
        assertSame(sub, c.getSubmission());
        assertEquals(SessionStatus.SUBMITTED, service.getSession(s.getId()).getStatus());
    }

    @Test
    @DisplayName("a missing idempotency key or an unknown session is rejected")
    void invalidCalls() {
        ConsentSession s = session(version());
        assertThrows(IllegalArgumentException.class, () -> service.submit(s.getId(), submission(" ")));
        assertThrows(IllegalArgumentException.class, () -> service.submit(s.getId(), null));
        assertThrows(NotFoundException.class, () -> service.submit("nope", submission("k1")));
        assertThrows(NotFoundException.class, () -> service.getConsent("nope"));
    }

    // ---- concurrency ----

    @Test
    @DisplayName("parallel submissions with different keys: exactly one is stored, the rest conflict")
    void parallelDifferentKeys() throws Exception {
        ConsentSession s = session(version());
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String key = "k" + i;
            futures.add(pool.submit(() -> {
                start.await();
                try { return service.submit(s.getId(), submission(key)); }
                catch (ConflictException e) { return e; }
            }));
        }
        start.countDown();
        int stored = 0, conflicts = 0;
        for (Future<Object> f : futures) {
            Object r = f.get(10, TimeUnit.SECONDS);
            if (r instanceof ConflictException) conflicts++; else stored++;
        }
        pool.shutdown();
        assertEquals(1, stored);
        assertEquals(n - 1, conflicts);
        assertTrue(consentStore.findBySession(s.getId()).isPresent());
    }

    @Test
    @DisplayName("parallel retries with the same key all get the same consent")
    void parallelSameKey() throws Exception {
        ConsentSession s = session(version());
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return service.submit(s.getId(), submission("same")).consent().getId();
            }));
        }
        start.countDown();
        Set<String> ids = new HashSet<>();
        for (Future<String> f : futures) ids.add(f.get(10, TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(1, ids.size());
    }

    // ---- form versions ----

    @Test
    @DisplayName("listActive returns only active versions, in order of creation")
    void listActive() {
        FormVersion a = version();
        FormVersion b = version();
        FormVersion c = version();
        b.setStatus(FormVersionStatus.RETIRED);
        assertEquals(List.of(a.getId(), c.getId()), formService.listActive().stream().map(FormVersion::getId).toList());
        assertThrows(NotFoundException.class, () -> formService.get("nope"));
    }

    /** Small helper so one test can compare statuses without extra imports. */
    enum StoredConsentStatus {
        READY, OTHER;
        static StoredConsentStatus of(StoredConsent c) { return c.getStatus() == ConsentStatus.READY ? READY : OTHER; }
    }
}
