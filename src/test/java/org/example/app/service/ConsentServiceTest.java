package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.service.ConsentService.CountersignCommand;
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

@DisplayName("ConsentService: list, countersign, and session list/cancel (in-memory stores, fake engine)")
class ConsentServiceTest {

    private static final String MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});

    static class TestClock extends Clock {
        volatile Instant now = T0;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static class FakeRuntime implements FormRuntime {
        volatile AssembledConsent result = new AssembledConsent("{\"resourceType\":\"Consent\"}", "h", true, List.of(), "<div>signed text</div>");
        final FormDefinition form = new FormDefinition("D;T;1", "", "", List.of(
                new FormBlock(BlockType.QUESTION, MUST, "Must", "", "", true, 1),
                new FormBlock(BlockType.QUESTION, OPT, "Opt", "", "", false, 2)));
        @Override public FormDefinition formFor(FormVersion v, SessionContext c) { return form; }
        @Override public AssembledConsent assemble(FormVersion v, ConsentRequest r) { return result; }
    }

    private final TestClock clock = new TestClock();
    private final FakeRuntime runtime = new FakeRuntime();
    private final FormVersionStore formStore = new InMemoryFormVersionStore();
    private final SessionStore sessionStore = new InMemorySessionStore();
    private final ConsentStore consentStore = new InMemoryConsentStore();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService formService = new FormVersionService(formStore, clock, () -> "id-" + ids.incrementAndGet());
    private final SessionService sessions = new SessionService(formStore, sessionStore, consentStore, runtime,
            new SubmissionMapper(clock), clock, () -> "id-" + ids.incrementAndGet(), Duration.ofMinutes(60));
    private final ConsentService service = new ConsentService(consentStore, sessionStore, formStore, clock);
    private final FormVersion version = formService.register("D;T;1", "t.json", "p.json");

    private StoredConsent submit(String patientRef, String patientName) {
        ConsentSession s = sessions.start(version.getId(), patientRef, "Organization/1", patientName, "Klinik");
        TabletSubmission t = new TabletSubmission();
        t.setIdempotencyKey("k-" + s.getId());
        t.getAnswers().put(MUST, Answer.YES);
        t.getAnswers().put(OPT, Answer.NO);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName(patientName);
        sp.setFormat("png");
        sp.setImageBase64(PNG);
        t.setSignature(sp);
        t.setSignedAt(clock.now.minusSeconds(30));
        StoredConsent c = sessions.submit(s.getId(), t).consent();
        clock.now = clock.now.plusSeconds(60); // each consent is a minute later than the one before
        return c;
    }

    private CountersignCommand cmd(String key) {
        return new CountersignCommand(key, "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now);
    }

    // ---- workflow state and listing ----

    @Test
    @DisplayName("a submitted consent waits for the countersignature, then is complete")
    void states() {
        StoredConsent c = submit("Patient/1", "Max Mustermann");
        assertEquals(WorkflowState.AWAITING_COUNTERSIGNATURE, service.get(c.getId()).consent().getWorkflowState());
        service.countersign(c.getId(), cmd("cs-1"));
        assertEquals(WorkflowState.COMPLETE, service.get(c.getId()).consent().getWorkflowState());
    }

    @Test
    @DisplayName("a consent that failed validation needs attention and cannot be countersigned")
    void failedNeedsAttention() {
        runtime.result = new AssembledConsent("{}", "h", false, List.of("ERROR bad"), "<div/>");
        StoredConsent c = submit("Patient/1", "Max");
        assertEquals(WorkflowState.NEEDS_ATTENTION, c.getWorkflowState());
        assertThrows(ConflictException.class, () -> service.countersign(c.getId(), cmd("cs-1")));
    }

    @Test
    @DisplayName("the list is newest first and knows patient, name and template")
    void listOrderAndJoin() {
        StoredConsent a = submit("Patient/A", "Anna Alt");
        StoredConsent b = submit("Patient/B", "Bernd Neu");
        List<ConsentService.ConsentView> all = service.list(null, null, 100);
        assertEquals(List.of(b.getId(), a.getId()), all.stream().map(v -> v.consent().getId()).toList());
        assertEquals("Patient/B", all.get(0).session().getPatientRef());
        assertEquals("Bernd Neu", all.get(0).session().getPatientName());
        assertEquals("D;T;1", all.get(0).templateKey());
    }

    @Test
    @DisplayName("filter by state and search by patient reference, name or consent id")
    void listFilters() {
        StoredConsent a = submit("Patient/100", "Anna Alt");
        StoredConsent b = submit("Patient/200", "Bernd Neu");
        service.countersign(a.getId(), cmd("cs-a"));
        assertEquals(List.of(a.getId()), ids(service.list(WorkflowState.COMPLETE, null, 100)));
        assertEquals(List.of(b.getId()), ids(service.list(WorkflowState.AWAITING_COUNTERSIGNATURE, null, 100)));
        assertEquals(List.of(), ids(service.list(WorkflowState.NEEDS_ATTENTION, null, 100)));
        assertEquals(List.of(b.getId()), ids(service.list(null, "patient/200", 100)));
        assertEquals(List.of(a.getId()), ids(service.list(null, "  ANNA ", 100)));
        assertEquals(List.of(b.getId()), ids(service.list(null, b.getId().substring(0, 4), 100)));
        assertEquals(List.of(), ids(service.list(null, "nobody", 100)));
    }

    @Test
    @DisplayName("limit is applied after sorting and kept within 1 to 1000")
    void listLimit() {
        submit("Patient/1", "A");
        StoredConsent newest = submit("Patient/2", "B");
        assertEquals(List.of(newest.getId()), ids(service.list(null, null, 1)));
        assertEquals(1, service.list(null, null, 0).size());
        assertEquals(2, service.list(null, null, 5000).size());
    }

    private static List<String> ids(List<ConsentService.ConsentView> v) { return v.stream().map(x -> x.consent().getId()).toList(); }

    @Test
    @DisplayName("an unknown consent is not found")
    void notFound() {
        assertThrows(NotFoundException.class, () -> service.get("nope"));
        assertThrows(NotFoundException.class, () -> service.countersign("nope", cmd("k")));
    }

    @Test
    @DisplayName("the stored consent keeps the text that was signed")
    void narrativeKept() {
        StoredConsent c = submit("Patient/1", "Max");
        assertEquals("<div>signed text</div>", service.get(c.getId()).consent().getNarrativeHtml());
    }

    // ---- countersign ----

    @Test
    @DisplayName("countersigning stores name, function, signature and time, and leaves the consent itself unchanged")
    void countersignStores() {
        StoredConsent c = submit("Patient/1", "Max");
        ConsentService.CountersignOutcome o = service.countersign(c.getId(), cmd("cs-1"));
        assertFalse(o.replay());
        Countersignature cs = service.get(c.getId()).consent().getCountersignature();
        assertEquals("Dr. Anna Beispiel", cs.getSignerName());
        assertEquals("Ärztin", cs.getFunction());
        assertArrayEquals(new byte[]{1, 2, 3}, cs.getImageData());
        assertEquals(clock.now, cs.getSignedAt());
        StoredConsent after = service.get(c.getId()).consent();
        assertEquals(c.getConsentJson(), after.getConsentJson());
        assertEquals(c.getTextHash(), after.getTextHash());
        assertEquals(ConsentStatus.READY, after.getStatus());
    }

    @Test
    @DisplayName("name and function are trimmed")
    void trimmed() {
        StoredConsent c = submit("Patient/1", "Max");
        service.countersign(c.getId(), new CountersignCommand("k", "  Dr. A  ", " Arzt ", " image/png ", PNG, clock.now));
        Countersignature cs = service.get(c.getId()).consent().getCountersignature();
        assertEquals("Dr. A", cs.getSignerName());
        assertEquals("Arzt", cs.getFunction());
        assertEquals("image/png", cs.getFormat());
    }

    @Test
    @DisplayName("the same key again is a replay, another key is a conflict")
    void replayAndConflict() {
        StoredConsent c = submit("Patient/1", "Max");
        service.countersign(c.getId(), cmd("cs-1"));
        ConsentService.CountersignOutcome again = service.countersign(c.getId(), cmd("cs-1"));
        assertTrue(again.replay());
        assertEquals("Dr. Anna Beispiel", again.consent().getCountersignature().getSignerName());
        CountersignCommand other = new CountersignCommand("cs-2", "Dr. Anderer", "Arzt", "image/png", PNG, clock.now);
        assertThrows(ConflictException.class, () -> service.countersign(c.getId(), other));
        assertEquals("Dr. Anna Beispiel", service.get(c.getId()).consent().getCountersignature().getSignerName());
    }

    @Test
    @DisplayName("missing name, function, signature or time are all reported together and nothing is stored")
    void rejected() {
        StoredConsent c = submit("Patient/1", "Max");
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class,
                () -> service.countersign(c.getId(), new CountersignCommand("k", " ", null, "", "", null)));
        Set<SubmissionProblem.Code> codes = new HashSet<>();
        e.getProblems().forEach(p -> codes.add(p.getCode()));
        assertTrue(codes.containsAll(List.of(SubmissionProblem.Code.SIGNER_NAME_MISSING, SubmissionProblem.Code.SIGNER_FUNCTION_MISSING,
                SubmissionProblem.Code.SIGNATURE_FORMAT_MISSING, SubmissionProblem.Code.SIGNATURE_IMAGE_INVALID,
                SubmissionProblem.Code.SIGNED_AT_MISSING)), codes.toString());
        assertNull(service.get(c.getId()).consent().getCountersignature());
        // the key was not used up, the corrected call works
        assertFalse(service.countersign(c.getId(), cmd("k")).replay());
    }

    @Test
    @DisplayName("an image that is not Base64 is rejected")
    void badImage() {
        StoredConsent c = submit("Patient/1", "Max");
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class, () -> service.countersign(c.getId(),
                new CountersignCommand("k", "Dr. A", "Arzt", "image/png", "***not base64***", clock.now)));
        assertEquals(SubmissionProblem.Code.SIGNATURE_IMAGE_INVALID, e.getProblems().get(0).getCode());
    }

    @Test
    @DisplayName("a signing time in the future (beyond 5 minutes) or before the patient's signature is rejected")
    void timeRules() {
        StoredConsent c = submit("Patient/1", "Max"); // patient signed 30 s before T0
        Instant patient = c.getSignedAt();
        assertThrows(SubmissionRejectedException.class, () -> service.countersign(c.getId(),
                new CountersignCommand("k1", "Dr. A", "Arzt", "image/png", PNG, clock.now.plus(Duration.ofMinutes(6)))));
        assertThrows(SubmissionRejectedException.class, () -> service.countersign(c.getId(),
                new CountersignCommand("k2", "Dr. A", "Arzt", "image/png", PNG, patient.minus(Duration.ofMinutes(6)))));
        // within the 5 minute tolerance of the clocks of two devices
        service.countersign(c.getId(), new CountersignCommand("k3", "Dr. A", "Arzt", "image/png", PNG, patient.minus(Duration.ofMinutes(4))));
        assertNotNull(service.get(c.getId()).consent().getCountersignature());
    }

    @Test
    @DisplayName("name and function have a maximum length")
    void lengths() {
        StoredConsent c = submit("Patient/1", "Max");
        assertThrows(IllegalArgumentException.class, () -> service.countersign(c.getId(),
                new CountersignCommand("k", "x".repeat(201), "Arzt", "image/png", PNG, clock.now)));
        assertThrows(IllegalArgumentException.class, () -> service.countersign(c.getId(),
                new CountersignCommand("k", "Dr. A", "x".repeat(101), "image/png", PNG, clock.now)));
        assertThrows(IllegalArgumentException.class, () -> service.countersign(c.getId(), cmd(" ")));
    }

    @Test
    @DisplayName("two people countersigning at the same moment: exactly one wins, the other gets a conflict")
    void parallelCountersign() throws Exception {
        StoredConsent c = submit("Patient/1", "Max");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> results = new ArrayList<>();
        for (String key : List.of("cs-a", "cs-b")) {
            results.add(pool.submit(() -> {
                go.await();
                try { return service.countersign(c.getId(), cmd(key)); } catch (ConflictException e) { return e; }
            }));
        }
        go.countDown();
        int wins = 0, conflicts = 0;
        for (Future<Object> f : results) {
            Object r = f.get(5, TimeUnit.SECONDS);
            if (r instanceof ConflictException) conflicts++; else wins++;
        }
        pool.shutdown();
        assertEquals(1, wins);
        assertEquals(1, conflicts);
    }

    // ---- sessions: list, state, cancel ----

    @Test
    @DisplayName("the session list is newest first and shows open, expired, submitted and cancelled")
    void sessionStates() {
        ConsentSession open = sessions.start(version.getId(), "Patient/open", "Organization/1", null, "K");
        clock.now = clock.now.plusSeconds(10);
        ConsentSession cancelled = sessions.start(version.getId(), "Patient/c", "Organization/1", null, "K");
        sessions.cancel(cancelled.getId());
        clock.now = clock.now.plusSeconds(10);
        StoredConsent done = submit("Patient/done", "Max");
        clock.now = clock.now.plus(Duration.ofMinutes(70)); // everything still OPEN is now expired
        Map<String, SessionService.SessionState> state = new HashMap<>();
        for (ConsentSession s : sessions.listSessions()) state.put(s.getPatientRef(), sessions.stateOf(s));
        assertEquals(SessionService.SessionState.EXPIRED, state.get("Patient/open"));
        assertEquals(SessionService.SessionState.CANCELLED, state.get("Patient/c"));
        assertEquals(SessionService.SessionState.SUBMITTED, state.get("Patient/done"));
        assertEquals("Patient/done", sessions.listSessions().get(0).getPatientRef());
        assertNotNull(done);
        assertEquals(SessionService.SessionState.EXPIRED, sessions.stateOf(open));
    }

    @Test
    @DisplayName("a fresh session is OPEN in the list")
    void openState() {
        ConsentSession s = sessions.start(version.getId(), "Patient/1", "Organization/1", null, "K");
        assertEquals(SessionService.SessionState.OPEN, sessions.stateOf(s));
    }

    @Test
    @DisplayName("a cancelled session has no form and takes no submission; cancelling twice is fine")
    void cancelOpen() {
        ConsentSession s = sessions.start(version.getId(), "Patient/1", "Organization/1", null, "K");
        sessions.cancel(s.getId());
        sessions.cancel(s.getId());
        assertThrows(ConflictException.class, () -> sessions.getForm(s.getId()));
        TabletSubmission t = new TabletSubmission();
        t.setIdempotencyKey("k");
        assertThrows(ConflictException.class, () -> sessions.submit(s.getId(), t));
    }

    @Test
    @DisplayName("a session that was submitted cannot be cancelled")
    void cancelSubmitted() {
        StoredConsent c = submit("Patient/1", "Max");
        assertThrows(ConflictException.class, () -> sessions.cancel(c.getSessionId()));
        assertThrows(NotFoundException.class, () -> sessions.cancel("nope"));
    }
}
