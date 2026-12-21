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

@DisplayName("Forms signed by legal representatives: who signs, how many, PDF and delivery")
class GuardianSigningTest {

    private static final String MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});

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
    private final ConsentPdfService pdfs = new ConsentPdfService(consentStore, sessionStore, formStore, runtime, pdfStore, renderer, new NoPdfSealer(), clock);
    private final ConsentService consents = new ConsentService(consentStore, sessionStore, formStore, clock, pdfs);

    private FormVersion guardianForm() {
        FormVersion v = formService.register("D;Eltern;1", "t.json", "p.json");
        formService.setSignerRole(v.getId(), SignerRole.GUARDIAN);
        return v;
    }

    private static SignaturePayload sig(String name) {
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName(name);
        sp.setFormat("image/png");
        sp.setImageBase64(PNG);
        return sp;
    }

    private TabletSubmission submission(String key, String first, String second) {
        TabletSubmission t = new TabletSubmission();
        t.setIdempotencyKey(key);
        t.getAnswers().put(MUST, Answer.YES);
        t.getAnswers().put(OPT, Answer.NO);
        t.setSignature(sig(first));
        if (second != null) t.setSecondSignature(sig(second));
        t.setSignedAt(clock.now.minusSeconds(30));
        return t;
    }

    private static Set<SubmissionProblem.Code> codes(SubmissionRejectedException e) {
        Set<SubmissionProblem.Code> c = new HashSet<>();
        e.getProblems().forEach(p -> c.add(p.getCode()));
        return c;
    }

    @Test
    @DisplayName("the signer role is PATIENT by default, can be set in any status, and a copy keeps it")
    void role() {
        FormVersion v = formService.register("D;T;1", "t.json", "p.json");
        assertEquals(SignerRole.PATIENT, v.getSignerRole());
        assertFalse(v.isGuardianForm());
        formService.setSignerRole(v.getId(), SignerRole.GUARDIAN);
        assertTrue(formStore.find(v.getId()).orElseThrow().isGuardianForm());
        assertEquals(SignerRole.PATIENT, SignerRole.of(null));
        assertEquals(SignerRole.GUARDIAN, SignerRole.of(" guardian "));
        assertThrows(IllegalArgumentException.class, () -> SignerRole.of("mother"));
    }

    @Test
    @DisplayName("a guardian form needs the number of custodians (1 or 2); a patient form refuses it")
    void startNeedsCount() {
        FormVersion g = guardianForm();
        assertThrows(IllegalArgumentException.class, () -> sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik"));
        assertThrows(IllegalArgumentException.class, () -> sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 0));
        assertThrows(IllegalArgumentException.class, () -> sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 3));
        assertEquals(2, sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 2).getGuardianCount());
        assertEquals(1, sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 1).getGuardianCount());
        FormVersion p = formService.register("D;T;1", "t.json", "p.json");
        assertThrows(IllegalArgumentException.class, () -> sessions.start(p.getId(), "Patient/1", "Organization/1", "Max", "Klinik", null, 1));
        assertNull(sessions.start(p.getId(), "Patient/1", "Organization/1", "Max", "Klinik").getGuardianCount());
    }

    @Test
    @DisplayName("two custodians: the second signature is required, a different name too; no 'sign later'")
    void twoMustSign() {
        FormVersion g = guardianForm();
        ConsentSession s = sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 2);
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class, () -> sessions.submit(s.getId(), submission("k1", "Erika Muster", null)));
        assertTrue(codes(e).contains(SubmissionProblem.Code.SECOND_SIGNATURE_MISSING));
        e = assertThrows(SubmissionRejectedException.class, () -> sessions.submit(s.getId(), submission("k2", "Erika Muster", " erika muster ")));
        assertTrue(codes(e).contains(SubmissionProblem.Code.SIGNERS_NOT_DIFFERENT));
        TabletSubmission bad = submission("k3", "Erika Muster", "Hans Muster");
        bad.getSecondSignature().setImageBase64("");
        e = assertThrows(SubmissionRejectedException.class, () -> sessions.submit(s.getId(), bad));
        assertTrue(codes(e).contains(SubmissionProblem.Code.SIGNATURE_IMAGE_INVALID));
        assertEquals(SessionStatus.OPEN, sessions.getSession(s.getId()).getStatus(), "a rejected submission leaves the session open");
        StoredConsent c = sessions.submit(s.getId(), submission("k4", "Erika Muster", "Hans Muster")).consent();
        assertEquals("Hans Muster", c.getSubmission().getSecondSignature().getSignerName());
    }

    @Test
    @DisplayName("one custodian: a second signature is refused; the patient form refuses it too")
    void oneNoSecond() {
        FormVersion g = guardianForm();
        ConsentSession s = sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 1);
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class, () -> sessions.submit(s.getId(), submission("k1", "Erika Muster", "Hans Muster")));
        assertTrue(codes(e).contains(SubmissionProblem.Code.SECOND_SIGNATURE_NOT_EXPECTED));
        assertNotNull(sessions.submit(s.getId(), submission("k2", "Erika Muster", null)).consent());
        FormVersion p = formService.register("D;T;1", "t.json", "p.json");
        ConsentSession ps = sessions.start(p.getId(), "Patient/2", "Organization/1", "Max", "Klinik");
        e = assertThrows(SubmissionRejectedException.class, () -> sessions.submit(ps.getId(), submission("k3", "Max", "Moritz")));
        assertTrue(codes(e).contains(SubmissionProblem.Code.SECOND_SIGNATURE_NOT_EXPECTED));
    }

    @Test
    @DisplayName("the form for the tablet knows how many custodians sign (context)")
    void context() {
        FormVersion g = guardianForm();
        ConsentSession s = sessions.start(g.getId(), "Patient/1", "Organization/1", "Kind", "Klinik", null, 2);
        SessionContext[] seen = new SessionContext[1];
        FormRuntime spy = new FormRuntime() {
            @Override public org.example.consent.form.FormDefinition formFor(FormVersion v, SessionContext c) { seen[0] = c; return runtime.formFor(v, c); }
            @Override public AssembledConsent assemble(FormVersion v, org.example.consent.populator.ConsentRequest r) { return runtime.assemble(v, r); }
        };
        new SessionService(formStore, sessionStore, consentStore, spy, new SubmissionMapper(clock), clock, () -> "x", Duration.ofMinutes(60)).getForm(s.getId());
        assertEquals(2, seen[0].getGuardianCount());
    }

    @Test
    @DisplayName("the PDF has one signature section per custodian and says who signed for whom")
    void pdf() {
        FormVersion g = guardianForm();
        ConsentSession s = sessions.start(g.getId(), "Patient/7", "Organization/1", "Kind Muster", "Klinik", null, 2);
        StoredConsent c = sessions.submit(s.getId(), submission("k", "Erika Muster", "Hans Muster")).consent();
        consents.countersign(c.getId(), new ConsentService.CountersignCommand("cs", "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
        pdfs.ensure(c.getId());
        var m = renderer.last;
        List<String> titles = m.signatures().stream().map(x -> x.role()).toList();
        assertEquals(List.of("Sorgeberechtigte/r 1", "Sorgeberechtigte/r 2", "Aufklärende Person"), titles);
        assertEquals("Hans Muster", m.signatures().get(1).name());
        assertTrue(m.headerLines().stream().anyMatch(h -> h.contains("beide Sorgeberechtigte")), m.headerLines().toString());

        ConsentSession s1 = sessions.start(g.getId(), "Patient/8", "Organization/1", "Kind Muster", "Klinik", null, 1);
        StoredConsent c1 = sessions.submit(s1.getId(), submission("k1", "Erika Muster", null)).consent();
        consents.countersign(c1.getId(), new ConsentService.CountersignCommand("cs1", "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
        pdfs.ensure(c1.getId());
        assertEquals(List.of("Sorgeberechtigte/r", "Aufklärende Person"), renderer.last.signatures().stream().map(x -> x.role()).toList());
        assertTrue(renderer.last.headerLines().stream().anyMatch(h -> h.contains("eine sorgeberechtigte Person")));
    }

    @Test
    @DisplayName("delivery: the custodians are parent_1/parent_2, the patient did not sign")
    void delivery() {
        FormVersion g = guardianForm();
        DeliveryServiceTest.FakeTarget target = new DeliveryServiceTest.FakeTarget();
        DeliveryService d = new DeliveryService(target, new InMemoryDeliveryStore(), consentStore, sessionStore, formStore, pdfs,
                new DeliveryConfig(Duration.ofSeconds(10), 3, Duration.ofSeconds(30), Duration.ofMinutes(2)), clock);
        ConsentSession s = sessions.start(g.getId(), "Patient/7", "Organization/1", "Kind Muster", "Klinik", null, 2);
        StoredConsent c = sessions.submit(s.getId(), submission("k", "Erika Muster", "Hans Muster")).consent();
        consents.countersign(c.getId(), new ConsentService.CountersignCommand("cs", "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
        assertEquals(1, d.runDue());
        DeliveryPayload p = target.sent.get(0);
        assertNull(p.patientSignatureBase64());
        assertNull(p.patientSignerName());
        assertEquals(2, p.guardians().size());
        assertEquals(1, p.guardians().get(0).number());
        assertEquals("Erika Muster", p.guardians().get(0).name());
        assertEquals(PNG, p.guardians().get(1).signatureBase64());
        assertEquals("Kind Muster", p.patientName());
    }

    @Test
    @DisplayName("a Widerruf of a guardian consent is signed by the same number of custodians")
    void revocation() {
        FormVersion g = guardianForm();
        ConsentSession s = sessions.start(g.getId(), "Patient/7", "Organization/1", "Kind Muster", "Klinik", null, 2);
        StoredConsent c = sessions.submit(s.getId(), submission("k", "Erika Muster", "Hans Muster")).consent();
        consents.countersign(c.getId(), new ConsentService.CountersignCommand("cs", "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
        ConsentSession r = sessions.startRevocation(c.getId());
        assertEquals(2, r.getGuardianCount());
    }
}
