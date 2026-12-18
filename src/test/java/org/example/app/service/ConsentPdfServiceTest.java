package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.pdf.ConsentPdfRenderer;
import org.example.app.pdf.PdfDocumentModel;
import org.example.app.pdf.seal.NoPdfSealer;
import org.example.app.pdf.seal.PdfSealer;
import org.example.app.service.ConsentService.CountersignCommand;
import org.example.app.store.*;
import org.example.consent.form.BlockType;
import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("ConsentPdfService: PDF of a complete consent, hash, seal, verify (fake renderer)")
class ConsentPdfServiceTest {

    private static final String MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final String PNG = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});

    static class TestClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-17T08:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static class FakeRuntime implements FormRuntime {
        final FormDefinition form = new FormDefinition("D;T;1", "", "", List.of(
                new FormBlock(BlockType.INFO, "I", "Info", "", "<p>nur Information</p>", false, 0),
                new FormBlock(BlockType.QUESTION, MUST, "Pflichtfrage", "", "", true, 1),
                new FormBlock(BlockType.QUESTION, OPT, "Freiwillige Frage", "", "", false, 2)));
        @Override public FormDefinition formFor(FormVersion v, SessionContext c) { return form; }
        @Override public AssembledConsent assemble(FormVersion v, ConsentRequest r) {
            return new AssembledConsent("{\"resourceType\":\"Consent\"}", "texthash", true, List.of(), "<h3>Titel</h3><p>Text der Einwilligung</p>");
        }
    }

    /** "Renders" the model into readable bytes so tests can see what went in; counts the calls. */
    static class FakeRenderer implements ConsentPdfRenderer {
        final AtomicInteger calls = new AtomicInteger();
        volatile PdfDocumentModel last;
        volatile boolean fail;
        @Override public byte[] render(PdfDocumentModel m) {
            if (fail) throw new IllegalStateException("renderer broke");
            last = m;
            return ("%PDF-fake call " + calls.incrementAndGet() + " " + m.createdAt() + " " + m.headerLines()).getBytes(StandardCharsets.UTF_8);
        }
    }

    static class FakeSealer implements PdfSealer {
        @Override public Result seal(byte[] pdf, String reason) {
            byte[] out = Arrays.copyOf(pdf, pdf.length + 5);
            System.arraycopy("SEAL!".getBytes(StandardCharsets.UTF_8), 0, out, pdf.length, 5);
            return new Result(out, true, "fake seal: " + reason);
        }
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
            new SubmissionMapper(clock), clock, () -> "id-" + ids.incrementAndGet(), Duration.ofMinutes(60));
    private final FormVersion version = formService.register("D;T;1", "t.json", "p.json");

    private ConsentPdfService pdfService(PdfSealer sealer) {
        return new ConsentPdfService(consentStore, sessionStore, formStore, runtime, pdfStore, renderer, sealer, clock);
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

    private CountersignCommand cmd(String key) {
        return new CountersignCommand(key, "Dr. Anna Beispiel", "Ärztin", "image/png", PNG, clock.now);
    }

    private StoredConsent complete(ConsentService cs, String ref, String name) {
        StoredConsent c = submit(ref, name);
        cs.countersign(c.getId(), cmd("cs-" + c.getId()));
        return c;
    }

    @Test
    @DisplayName("an incomplete consent gets no PDF")
    void notComplete() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        StoredConsent c = submit("Patient/1", "Max");
        assertThrows(ConflictException.class, () -> svc.ensure(c.getId()));
        assertThrows(NotFoundException.class, () -> svc.ensure("nope"));
        assertEquals(0, renderer.calls.get());
    }

    @Test
    @DisplayName("countersigning creates the PDF; its hash is the SHA-256 of the stored bytes")
    void createdOnCountersign() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = complete(cs, "Patient/1", "Max Mustermann");
        ConsentPdf p = svc.find(c.getId()).orElseThrow();
        assertEquals(ConsentPdfService.sha256(p.getBytes()), p.getSha256());
        assertEquals(64, p.getSha256().length());
        assertFalse(p.isSealed());
        assertTrue(p.getSealDescription().contains("not sealed"));
        assertEquals(1, renderer.calls.get());
    }

    @Test
    @DisplayName("the model has patient, form, text, answers with names and both signatures")
    void model() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        complete(cs, "Patient/42", "Max Mustermann");
        PdfDocumentModel m = renderer.last;
        String header = String.join("|", m.headerLines());
        assertTrue(header.contains("Max Mustermann") && header.contains("Patient/42") && header.contains("Klinik Testhausen") && header.contains("D;T;1"));
        assertEquals(List.of("Titel", "Text der Einwilligung"), m.text().stream().map(b -> b.text()).toList());
        assertEquals(2, m.answers().size());
        assertEquals("Pflichtfrage (erforderlich)", m.answers().get(0).label());
        assertEquals("Ja", m.answers().get(0).answer());
        assertEquals("Freiwillige Frage", m.answers().get(1).label());
        assertEquals("Nein", m.answers().get(1).answer());
        assertEquals(2, m.signatures().size());
        assertEquals("Max Mustermann", m.signatures().get(0).name());
        assertArrayEquals(new byte[]{1, 2, 3}, m.signatures().get(0).png());
        assertEquals("Dr. Anna Beispiel", m.signatures().get(1).name());
        assertEquals("Ärztin", m.signatures().get(1).function());
        assertTrue(m.signatures().get(1).signedAt().contains("2026"));
        assertTrue(m.footer().contains("texthash"));
    }

    @Test
    @DisplayName("answers use the readable name from the template, not the technical module name")
    void readableNames() {
        FormBlock label = new FormBlock(BlockType.QUESTION, "k", "PATDAT_erheben_speichern_nutzen", "", "", true, 1,
                "Patientendaten erheben, speichern, nutzen", null);
        assertEquals("Patientendaten erheben, speichern, nutzen", ConsentPdfService.readableName(label));
        FormBlock title = new FormBlock(BlockType.QUESTION, "k", "TECH", "<h3 style=\"x\">5. <b>Geltungsdauer</b></h3>", "", false, 1,
                "Label", "Kurz");
        assertEquals("5. Geltungsdauer", ConsentPdfService.readableName(title));
        FormBlock plain = new FormBlock(BlockType.QUESTION, "k", "TECH", "", "", false, 1);
        assertEquals("TECH", ConsentPdfService.readableName(plain));
        FormBlock lng = new FormBlock(BlockType.QUESTION, "k", "TECH", "x".repeat(400), "", false, 1);
        assertEquals(160, ConsentPdfService.readableName(lng).length());
    }

    @Test
    @DisplayName("the PDF is created once: later calls return the same bytes and do not render again")
    void immutable() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = complete(cs, "Patient/1", "Max");
        ConsentPdf first = svc.ensure(c.getId());
        clock.now = clock.now.plusSeconds(3600);
        ConsentPdf again = svc.ensure(c.getId());
        assertSame(first, again);
        assertEquals(first.getSha256(), again.getSha256());
        assertEquals(1, renderer.calls.get());
    }

    @Test
    @DisplayName("the hash covers the sealed bytes, and the seal is recorded")
    void sealed() {
        ConsentPdfService svc = pdfService(new FakeSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = complete(cs, "Patient/1", "Max");
        ConsentPdf p = svc.find(c.getId()).orElseThrow();
        assertTrue(p.isSealed());
        assertTrue(p.getSealDescription().contains(c.getId()));
        assertTrue(new String(p.getBytes(), StandardCharsets.UTF_8).endsWith("SEAL!"));
        assertEquals(ConsentPdfService.sha256(p.getBytes()), p.getSha256());
    }

    @Test
    @DisplayName("verify: the exact bytes are known, any change (one byte) is not")
    void verify() {
        ConsentPdfService svc = pdfService(new FakeSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = complete(cs, "Patient/1", "Max");
        byte[] bytes = svc.find(c.getId()).orElseThrow().getBytes();

        ConsentPdfService.Verification ok = svc.verify(bytes);
        assertTrue(ok.known());
        assertEquals(c.getId(), ok.consentId());
        assertTrue(ok.sealed());
        assertNotNull(ok.createdAt());

        byte[] changed = bytes.clone();
        changed[changed.length / 2] ^= 1;
        ConsentPdfService.Verification bad = svc.verify(changed);
        assertFalse(bad.known());
        assertNull(bad.consentId());
        assertNotEquals(ok.sha256(), bad.sha256());

        assertFalse(svc.verify(new byte[0]).known());
        assertFalse(svc.verify(Arrays.copyOf(bytes, bytes.length - 1)).known());
    }

    @Test
    @DisplayName("two consents have two different PDFs, verify tells them apart")
    void twoConsents() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent a = complete(cs, "Patient/A", "Anna");
        StoredConsent b = complete(cs, "Patient/B", "Bernd");
        ConsentPdf pa = svc.find(a.getId()).orElseThrow(), pb = svc.find(b.getId()).orElseThrow();
        assertNotEquals(pa.getSha256(), pb.getSha256());
        assertEquals(a.getId(), svc.verify(pa.getBytes()).consentId());
        assertEquals(b.getId(), svc.verify(pb.getBytes()).consentId());
    }

    @Test
    @DisplayName("if the PDF cannot be created, the countersignature still counts; the PDF can be requested again")
    void failureDoesNotLoseTheSignature() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        renderer.fail = true;
        StoredConsent c = complete(cs, "Patient/1", "Max");
        assertEquals(WorkflowState.COMPLETE, consentStore.find(c.getId()).orElseThrow().getWorkflowState());
        assertTrue(svc.find(c.getId()).isEmpty());
        assertThrows(IllegalStateException.class, () -> svc.ensure(c.getId()));
        renderer.fail = false;
        assertNotNull(svc.ensure(c.getId()));
        assertTrue(svc.find(c.getId()).isPresent());
    }

    @Test
    @DisplayName("replaying the countersignature does not create a second PDF")
    void replay() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = submit("Patient/1", "Max");
        cs.countersign(c.getId(), cmd("same"));
        assertTrue(cs.countersign(c.getId(), cmd("same")).replay());
        assertEquals(1, renderer.calls.get());
    }

    @Test
    @DisplayName("parallel requests for the PDF end with one stored PDF; everyone gets that one")
    void parallel() throws Exception {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock);
        StoredConsent c = complete(cs, "Patient/1", "Max"); // no PDF yet: ConsentService has no PdfService
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> hashes = new ArrayList<>();
        for (int i = 0; i < 4; i++) hashes.add(pool.submit(() -> { go.await(); return svc.ensure(c.getId()).getSha256(); }));
        go.countDown();
        Set<String> distinct = new HashSet<>();
        for (Future<String> f : hashes) distinct.add(f.get(5, TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(1, distinct.size());
        assertEquals(distinct.iterator().next(), svc.find(c.getId()).orElseThrow().getSha256());
    }

    @Test
    @DisplayName("a stored PDF cannot be changed through the object it hands out")
    void defensiveCopy() {
        ConsentPdfService svc = pdfService(new NoPdfSealer());
        ConsentService cs = new ConsentService(consentStore, sessionStore, formStore, clock, svc);
        StoredConsent c = complete(cs, "Patient/1", "Max");
        ConsentPdf p = svc.find(c.getId()).orElseThrow();
        byte[] copy = p.getBytes();
        copy[0] = 0;
        assertEquals(p.getSha256(), ConsentPdfService.sha256(p.getBytes()));
    }
}
