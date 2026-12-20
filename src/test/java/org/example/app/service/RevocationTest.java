package org.example.app.service;

import org.example.app.delivery.*;
import org.example.app.domain.*;
import org.example.app.pdf.ConsentPdfRenderer;
import org.example.app.pdf.PdfDocumentModel;
import org.example.app.pdf.seal.NoPdfSealer;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Widerruf: start, answer rules, list links, PDF text, delivery order (in-memory stores, fake engine)")
class RevocationTest {

    private static final String MUST = "D;Must;1", OPT = "D;Opt;1", OPT2 = "D;Opt2;1";
    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});

    static class TestClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-20T08:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static class FakeRuntime implements FormRuntime {
        final FormDefinition form = new FormDefinition("D;T;1", "", "", List.of(
                new FormBlock(BlockType.INFO, "I", "Info", "", "<p>Information</p>", false, 0),
                new FormBlock(BlockType.QUESTION, MUST, "Pflichtfrage", "", "", true, 1),
                new FormBlock(BlockType.QUESTION, OPT, "Datenweitergabe", "", "", false, 2),
                new FormBlock(BlockType.QUESTION, OPT2, "Rekontaktierung", "", "", false, 3)));
        @Override public FormDefinition formFor(FormVersion v, SessionContext c) { return form; }
        @Override public AssembledConsent assemble(FormVersion v, ConsentRequest r) {
            return new AssembledConsent("{\"resourceType\":\"Consent\",\"status\":\"active\"}", "texthash", true, List.of(), "<p>Text</p>");
        }
    }

    static class FakeRenderer implements ConsentPdfRenderer {
        volatile PdfDocumentModel last;
        @Override public byte[] render(PdfDocumentModel m) { last = m; return ("%PDF " + m.title()).getBytes(java.nio.charset.StandardCharsets.UTF_8); }
    }

    static class FakeTarget implements DeliveryTarget {
        final List<DeliveryPayload> sent = new ArrayList<>();
        final Deque<DeliveryException> script = new ArrayDeque<>();
        @Override public String name() { return "fake"; }
        @Override public String describe() { return "fake"; }
        @Override public String deliver(DeliveryPayload p) throws DeliveryException {
            DeliveryException e = script.poll();
            if (e != null) throw e;
            sent.add(p);
            return "ref";
        }
        @Override public String ping() { return "pong"; }
    }

    private final TestClock clock = new TestClock();
    private final FakeRuntime runtime = new FakeRuntime();
    private final FakeRenderer renderer = new FakeRenderer();
    private final FormVersionStore formStore = new InMemoryFormVersionStore();
    private final SessionStore sessionStore = new InMemorySessionStore();
    private final ConsentStore consentStore = new InMemoryConsentStore();
    private final PdfStore pdfStore = new InMemoryPdfStore();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService formService = new FormVersionService(formStore, clock, () -> "id-" + ids.incrementAndGet());
    private final SessionService sessions = new SessionService(formStore, sessionStore, consentStore, runtime,
            new SubmissionMapper(clock), clock, () -> "c" + ids.incrementAndGet(), Duration.ofMinutes(60));
    private final ConsentPdfService pdfs = new ConsentPdfService(consentStore, sessionStore, formStore, runtime, pdfStore, renderer, new NoPdfSealer(), clock);
    private final ConsentService consents = new ConsentService(consentStore, sessionStore, formStore, clock, pdfs);
    private final FormVersion version = formService.register("D;T;1", "t.json", "p.json");

    private static TabletSubmission submission(String key, Answer must, Answer opt, Answer opt2, Instant at) {
        TabletSubmission t = new TabletSubmission();
        t.setIdempotencyKey(key);
        t.getAnswers().put(MUST, must);
        t.getAnswers().put(OPT, opt);
        t.getAnswers().put(OPT2, opt2);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Max Mustermann");
        sp.setFormat("image/png");
        sp.setImageBase64(PNG);
        t.setSignature(sp);
        t.setSignedAt(at);
        return t;
    }

    private void countersign(StoredConsent c) {
        consents.countersign(c.getId(), new CountersignCommand("cs-" + c.getId(), "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now));
    }

    /** A complete consent: MUST yes, OPT yes, OPT2 no. */
    private StoredConsent completeConsent() {
        ConsentSession s = sessions.start(version.getId(), "Patient/7", "Organization/1", "Max Mustermann", "Klinik Testhausen");
        StoredConsent c = sessions.submit(s.getId(), submission("k" + s.getId(), Answer.YES, Answer.YES, Answer.NO, clock.now.minusSeconds(60))).consent();
        countersign(c);
        clock.now = clock.now.plusSeconds(600);
        return consentStore.find(c.getId()).orElseThrow();
    }

    private StoredConsent revoke(ConsentSession rs, Answer must, Answer opt, Answer opt2) {
        return sessions.submit(rs.getId(), submission("k" + rs.getId(), must, opt, opt2, clock.now.minusSeconds(30))).consent();
    }

    @Test @DisplayName("only a complete consent can be revoked")
    void needsCompleteConsent() {
        ConsentSession s = sessions.start(version.getId(), "Patient/7", "Organization/1", "Max", "Klinik");
        StoredConsent c = sessions.submit(s.getId(), submission("k", Answer.YES, Answer.YES, Answer.NO, clock.now.minusSeconds(10))).consent();
        assertThrows(ConflictException.class, () -> sessions.startRevocation(c.getId()));
        assertThrows(NotFoundException.class, () -> sessions.startRevocation("nope"));
    }

    @Test @DisplayName("the revocation session keeps patient, institution and form version of the original")
    void sessionCopiesTheOriginal() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        assertEquals(c.getId(), r.getRevokesConsentId());
        assertTrue(r.isRevocation());
        assertEquals("Patient/7", r.getPatientRef());
        assertEquals("Max Mustermann", r.getPatientName());
        assertEquals("Klinik Testhausen", r.getInstitutionName());
        assertEquals(version.getId(), r.getFormVersionId());
        SessionService.RevocationInfo info = sessions.revocationInfo(r).orElseThrow();
        assertEquals(List.of(MUST, OPT), info.acceptedModuleKeys(), "only the questions answered yes can be withdrawn");
        assertEquals(c.getSignedAt(), info.originalSignedAt());
        assertTrue(sessions.revocationInfo(sessions.start(version.getId(), "Patient/8", "Organization/1", "x", "y")).isEmpty());
    }

    @Test @DisplayName("a consent has one revocation at a time; cancelling the session frees it")
    void onlyOneRevocation() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        assertThrows(ConflictException.class, () -> sessions.startRevocation(c.getId()));
        sessions.cancel(r.getId());
        assertNotNull(sessions.startRevocation(c.getId()));
    }

    @Test @DisplayName("a revocation may decline the mandatory question; an ordinary consent may not")
    void mandatoryMayBeWithdrawn() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        StoredConsent rc = revoke(r, Answer.NO, Answer.NO, Answer.NO);
        assertEquals(ConsentStatus.READY, rc.getStatus());
        ConsentSession ordinary = sessions.start(version.getId(), "Patient/9", "Organization/1", "x", "y");
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class,
                () -> sessions.submit(ordinary.getId(), submission("o", Answer.NO, Answer.NO, Answer.NO, clock.now.minusSeconds(5))));
        assertTrue(e.getProblems().stream().anyMatch(p -> p.getCode() == SubmissionProblem.Code.MANDATORY_DECLINED));
    }

    @Test @DisplayName("a revocation cannot grant a consent, and must withdraw something")
    void answerRules() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        SubmissionRejectedException grant = assertThrows(SubmissionRejectedException.class,
                () -> revoke(r, Answer.YES, Answer.NO, Answer.YES)); // OPT2 was NO before
        assertTrue(grant.getProblems().stream().anyMatch(p -> p.getCode() == SubmissionProblem.Code.REVOCATION_GRANTS_NEW_CONSENT && OPT2.equals(p.getModuleKey())));
        SubmissionRejectedException none = assertThrows(SubmissionRejectedException.class,
                () -> revoke(r, Answer.YES, Answer.YES, Answer.NO)); // nothing changed
        assertTrue(none.getProblems().stream().anyMatch(p -> p.getCode() == SubmissionProblem.Code.REVOCATION_CHANGES_NOTHING));
        assertEquals(SessionStatus.OPEN, sessionStore.find(r.getId()).orElseThrow().getStatus(), "a rejected submission leaves the session open");
        assertEquals(ConsentStatus.READY, revoke(r, Answer.YES, Answer.NO, Answer.NO).getStatus());
    }

    @Test @DisplayName("the list links the original and the revocation; the original cannot be revoked twice, the revocation can be revoked further")
    void chain() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        ConsentService.ConsentView before = consents.get(c.getId());
        assertEquals(r.getId(), before.revocationSessionId());
        assertNull(before.revocationConsentId());
        StoredConsent rc = revoke(r, Answer.YES, Answer.NO, Answer.NO); // withdraws only OPT
        assertEquals(rc.getId(), consents.get(c.getId()).revocationConsentId());
        assertEquals(c.getId(), consents.get(rc.getId()).revokesConsentId());
        assertNull(consents.get(c.getId()).revokesConsentId());
        // not yet countersigned: cannot be revoked further, and the original is blocked
        assertThrows(ConflictException.class, () -> sessions.startRevocation(rc.getId()));
        assertThrows(ConflictException.class, () -> sessions.startRevocation(c.getId()));
        countersign(rc);
        ConsentSession r2 = sessions.startRevocation(rc.getId());
        assertEquals(List.of(MUST), sessions.revocationInfo(r2).orElseThrow().acceptedModuleKeys(), "what is still valid after the first revocation");
        StoredConsent rc2 = revoke(r2, Answer.NO, Answer.NO, Answer.NO);
        countersign(rc2);
        assertThrows(ConflictException.class, () -> sessions.startRevocation(rc2.getId()));
        assertEquals(3, consents.list(null, null, 100).size());
    }

    @Test @DisplayName("the PDF of a revocation says Widerruf, names what is withdrawn and what stays")
    void pdfModel() {
        StoredConsent c = completeConsent();
        ConsentSession r = sessions.startRevocation(c.getId());
        StoredConsent rc = revoke(r, Answer.YES, Answer.NO, Answer.NO);
        countersign(rc);
        pdfs.ensure(rc.getId());
        PdfDocumentModel m = renderer.last;
        assertEquals("Widerruf der Einwilligung", m.title());
        assertTrue(m.headerLines().contains("Widerruf Nr. " + rc.getId()), m.headerLines().toString());
        assertTrue(m.headerLines().contains("Widerrufene Einwilligung Nr. " + c.getId()));
        assertFalse(m.headerLines().stream().anyMatch(l -> l.startsWith("Einwilligung Nr.")));
        Map<String, String> answers = new LinkedHashMap<>();
        m.answers().forEach(a -> answers.put(a.label(), a.answer()));
        assertEquals("Ja (bleibt bestehen)", answers.get("Pflichtfrage (erforderlich)"));
        assertEquals("Widerrufen", answers.get("Datenweitergabe"));
        assertEquals("Nein", answers.get("Rekontaktierung"));
        String text = m.text().toString();
        assertTrue(text.contains("Datenweitergabe") && text.contains("20.12.2026") && text.contains(c.getId()), text);
        assertTrue(text.contains("übrigen Einwilligungen bleiben"), text);
        assertTrue(m.footer().startsWith("Widerruf " + rc.getId()), m.footer());
        assertEquals(2, m.signatures().size());
        String detail = pdfs.revocationStatement(rc.getId()).orElseThrow().html();
        assertTrue(detail.contains("<li>Datenweitergabe</li>"), detail);
        assertTrue(pdfs.revocationStatement(c.getId()).isEmpty(), "an ordinary consent has no statement");
    }

    @Test @DisplayName("withdrawing everything is worded as a complete Widerruf")
    void completeRevocationWording() {
        StoredConsent c = completeConsent();
        StoredConsent rc = revoke(sessions.startRevocation(c.getId()), Answer.NO, Answer.NO, Answer.NO);
        countersign(rc);
        pdfs.ensure(rc.getId());
        String text = renderer.last.text().toString();
        assertTrue(text.contains("gesamte Einwilligung"), text);
        assertFalse(text.contains("übrigen Einwilligungen"), text);
    }

    @Test @DisplayName("the statement text is fixed and hashable")
    void statementText() {
        RevocationText.Statement s = RevocationText.of(Instant.parse("2026-12-19T22:30:00Z"), "abc", List.of("A & B", "C"), false);
        assertEquals("Ich widerrufe hiermit meine Einwilligung für die folgenden Bereiche vom 19.12.2026 (Einwilligung Nr. abc), für die Zukunft:\n- A & B\n- C\n"
                + "Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.\nMeine übrigen Einwilligungen bleiben unverändert bestehen.", s.plain());
        assertTrue(s.html().contains("<li>A &amp; B</li>"));
        RevocationText.Statement all = RevocationText.of(Instant.parse("2026-12-19T22:30:00Z"), "abc", List.of("A"), true);
        assertEquals("Ich widerrufe hiermit meine gesamte Einwilligung vom 19.12.2026 (Einwilligung Nr. abc), für die Zukunft.\n"
                + "Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.", all.plain());
    }

    @Test @DisplayName("delivery: the revocation waits for the withdrawn consent and carries it with")
    void deliveryOrder() {
        StoredConsent c = completeConsent();
        StoredConsent rc = revoke(sessions.startRevocation(c.getId()), Answer.YES, Answer.NO, Answer.NO);
        countersign(rc);
        FakeTarget target = new FakeTarget();
        target.script.add(new DeliveryException("server down", true)); // first attempt (the original) fails
        DeliveryService d = new DeliveryService(target, new InMemoryDeliveryStore(), consentStore, sessionStore, formStore, pdfs,
                new DeliveryConfig(Duration.ofSeconds(10), 3, Duration.ofSeconds(30), Duration.ofMinutes(2)), clock);
        d.runDue();
        assertTrue(target.sent.isEmpty(), "original failed, so the revocation must not overtake it");
        clock.now = clock.now.plusSeconds(120);
        d.runDue();
        assertEquals(List.of(c.getId(), rc.getId()), target.sent.stream().map(DeliveryPayload::consentId).toList());
        DeliveryPayload revocation = target.sent.get(1);
        assertEquals(c.getId(), revocation.revokesConsentId());
        assertTrue(revocation.revokedConsentJson().contains("\"Consent\""));
        assertNull(target.sent.get(0).revokesConsentId());
        assertEquals(Map.of(MUST, true, OPT, false, OPT2, false), revocation.answers());
    }
}
