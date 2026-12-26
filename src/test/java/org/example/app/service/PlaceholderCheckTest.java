package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.store.InMemoryFormVersionStore;
import org.example.app.store.InMemoryPolicyCatalogStore;
import org.example.app.store.InMemoryWithdrawalTemplateStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Placeholders left in a template: scanner and activation gate")
class PlaceholderCheckTest {

    private static final String KEY = "D;T;1";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);

    private static String template(String text, String unusedModuleText) {
        return "{\"templatesConsentTemplate\":[{\"domainName\":\"D\",\"name\":\"T\",\"version\":\"1\",\"modulesAssignedConsentModule\":[{\"moduleKey\":\"D;M1;1\",\"orderNumber\":1}]}],"
                + "\"modulesConsentModule\":[{\"domainName\":\"D\",\"name\":\"M1\",\"version\":\"1\",\"policiesAssignedConsentPolicy\":[{\"policyKey\":\"D;P;1\"}],"
                + "\"displayTextsConsentModule\":[{\"lang\":\"de\",\"value\":" + json(text) + "}]},"
                + "{\"domainName\":\"D\",\"name\":\"M2\",\"version\":\"1\",\"displayTextsConsentModule\":[{\"lang\":\"de\",\"value\":" + json(unusedModuleText) + "}]}]}";
    }

    private static String json(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    private static List<PlaceholderScanner.Finding> scan(String text) { return PlaceholderScanner.scan(template(text, "sauber"), KEY); }

    @Test
    @DisplayName("bracket text, a choice, red text and a note are found; a red bracket is one finding")
    void kinds() {
        List<PlaceholderScanner.Finding> f = scan("<p>Ich willige bei <span style=\"color: rgb(255, 0, 0);\">[der/dem Träger der Biobank]</span> ein"
                + " <em>[falls zutreffend</em>: und Bioproben] und <font color=\"red\">Name der Klinik</font>. NUMMERIERUNG ANPASSEN</p>");
        assertEquals(4, f.size(), f.toString());
        assertEquals("PLACEHOLDER", f.get(0).kind());
        assertEquals("[der/dem Träger der Biobank]", f.get(0).text());
        assertEquals("CHOICE", f.get(1).kind());
        assertEquals("[falls zutreffend: und Bioproben]", f.get(1).text());
        assertEquals("RED", f.get(2).kind());
        assertEquals("Name der Klinik", f.get(2).text());
        assertEquals("NOTE", f.get(3).kind());
        assertEquals("Modul M1", f.get(0).where());
    }

    @Test
    @DisplayName("a note inside a bracket is not reported twice")
    void noteInBracket() {
        List<PlaceholderScanner.Finding> f = scan("<p>Punkt 3 [NUMMERIERUNG ANPASSEN]</p>");
        assertEquals(1, f.size(), f.toString());
        assertEquals("PLACEHOLDER", f.get(0).kind());
    }

    @Test
    @DisplayName("a clean text has no findings; technical values such as policy keys are not looked at")
    void clean() {
        assertTrue(scan("<p>Ich willige ein. Alles ist ausgefüllt.</p>").isEmpty());
    }

    @Test
    @DisplayName("only the template's own modules count; the whole file when no template is named")
    void scope() {
        String t = template("sauber", "<p>[Adresse der Stelle]</p>");
        assertTrue(PlaceholderScanner.scan(t, KEY).isEmpty(), "M2 is not part of the template");
        List<PlaceholderScanner.Finding> all = PlaceholderScanner.scan(t, null);
        assertEquals(1, all.size());
        assertEquals("Modul M2", all.get(0).where());
        assertTrue(PlaceholderScanner.scan("not json", null).isEmpty());
        assertTrue(PlaceholderScanner.scan(null, null).isEmpty());
    }

    // ---- forms ----

    private final FormUploadServiceTest.FakeRuntime runtime = new FormUploadServiceTest.FakeRuntime();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService versions = new FormVersionService(new InMemoryFormVersionStore(), CLOCK, () -> "v" + ids.incrementAndGet());
    private final PolicyCatalogService catalog = new PolicyCatalogService(new InMemoryPolicyCatalogStore(), CLOCK);
    private final FormUploadService service = new FormUploadService(versions, runtime, CLOCK, json -> List.of(KEY),
            (json, key) -> List.of(new TemplatePolicyScanner.TemplatePolicy("2.16.840.1.113883.3.1937.777.24.5.3.2", "IDAT erheben", List.of("M1"))), catalog);
    private static final byte[] PROFILE = "{\"resourceType\":\"StructureDefinition\"}".getBytes(StandardCharsets.UTF_8);

    private FormVersion draft(String text) {
        catalog.put("2.16.840.1.113883.3.1937.777.24.5.3.2", "IDAT erheben", 30, true);
        return service.createDraft(template(text, "sauber").getBytes(StandardCharsets.UTF_8), PROFILE, null).version();
    }

    @Test
    @DisplayName("a draft with placeholders warns, and cannot be activated without a reason of at least 10 characters")
    void gate() {
        FormUploadService.DraftResult r = service.createDraft(template("<p>[Name der Klinik]</p>", "x").getBytes(StandardCharsets.UTF_8), PROFILE, null);
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("1 leftover placeholder")), r.warnings().toString());
        FormVersion d = draft("<p>[Name der Klinik]</p>");
        assertEquals(1, service.placeholders(d).size());

        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () -> service.activate(d.getId(), false, true));
        assertEquals("placeholders", e.getProblems().get(0).stage());
        assertTrue(e.getProblems().get(1).message().contains("[Name der Klinik]"));
        assertThrows(FormCheckFailedException.class, () -> service.activate(d.getId(), false, true, "too short", "anna"));
        assertThrows(FormCheckFailedException.class, () -> service.activate(d.getId(), false, true, "          ", "anna"));
        assertEquals(FormVersionStatus.DRAFT, versions.get(d.getId()).getStatus(), "still a draft after the refusals");

        FormVersion a = service.activate(d.getId(), false, true, "  Text wird vom Datenschutz geprüft, Name folgt  ", "anna").version();
        assertEquals(FormVersionStatus.ACTIVE, a.getStatus());
        assertEquals("Text wird vom Datenschutz geprüft, Name folgt", a.getPlaceholderConfirmation().reason());
        assertEquals("anna", a.getPlaceholderConfirmation().by());
        assertEquals(Instant.parse("2026-12-22T12:00:00Z"), a.getPlaceholderConfirmation().at());
        assertEquals(1, a.getPlaceholderConfirmation().count());
        assertEquals(1, versions.get(d.getId()).getPlaceholderConfirmation().count(), "kept with the stored version");
    }

    @Test
    @DisplayName("a clean template activates as before and has no confirmation, a reason is not needed")
    void cleanActivation() {
        FormVersion d = draft("<p>Alles ausgefüllt.</p>");
        FormVersion a = service.activate(d.getId(), false, true).version();
        assertEquals(FormVersionStatus.ACTIVE, a.getStatus());
        assertNull(a.getPlaceholderConfirmation());
    }

    @Test
    @DisplayName("the one-step upload refuses placeholders and points to the draft")
    void oneStep() {
        catalog.put("2.16.840.1.113883.3.1937.777.24.5.3.2", "IDAT erheben", 30, true);
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class,
                () -> service.upload(template("<p>[Name der Klinik]</p>", "x").getBytes(StandardCharsets.UTF_8), PROFILE, null));
        assertTrue(e.getProblems().stream().anyMatch(p -> p.stage().equals("placeholders") && p.message().contains("draft")), e.getProblems().toString());
        assertTrue(versions.listAll().isEmpty());
    }

    @Test
    @DisplayName("the one-step upload with a reason (bundled templates at start) is active and keeps reason and actor; a short reason is refused and nothing is stored")
    void oneStepWithReason() {
        catalog.put("2.16.840.1.113883.3.1937.777.24.5.3.2", "IDAT erheben", 30, true);
        byte[] t = template("<p>[Name der Klinik]</p>", "x").getBytes(StandardCharsets.UTF_8);
        assertThrows(FormCheckFailedException.class, () -> service.upload(t, PROFILE, null, "kurz", "system"));
        assertTrue(versions.listAll().isEmpty());
        FormVersion v = service.upload(t, PROFILE, null, "Bundled MII template as published", "system (bootstrap)").version();
        assertTrue(v.isActive());
        assertEquals("system (bootstrap)", v.getPlaceholderConfirmation().by());
        assertEquals(1, v.getPlaceholderConfirmation().count());
        assertEquals("Bundled MII template as published", v.getPlaceholderConfirmation().reason());
    }

    // ---- withdrawal templates ----

    private final WithdrawalTemplateService withdrawals = new WithdrawalTemplateService(new InMemoryWithdrawalTemplateStore(), new InMemoryFormVersionStore(), CLOCK);

    private static String resource(String name) throws Exception {
        try (InputStream in = PlaceholderCheckTest.class.getResourceAsStream("/gics/" + name)) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("the real MII withdrawal templates carry placeholders: refused without a reason, stored with it")
    void withdrawalGate() throws Exception {
        String file = resource("teilwiderruf.json");
        assertFalse(PlaceholderScanner.scan(file, null).isEmpty(), "the MII template has red placeholders such as the address of the contact point");
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () -> withdrawals.put("PARTIAL", file));
        assertEquals("placeholders", e.getProblems().get(0).stage());
        assertFalse(withdrawals.list().get(0).uploaded(), "nothing was stored");
        WithdrawalTemplateService.Info i = withdrawals.put("PARTIAL", file, "Stelle und Adresse werden vor dem Start eingetragen", "anna");
        assertTrue(i.uploaded());
        assertEquals("anna", i.placeholderConfirmation().by());
        assertEquals(i.placeholders().size(), i.placeholderConfirmation().count());
        assertFalse(i.placeholders().isEmpty());
        assertEquals(i.placeholderConfirmation().reason(), withdrawals.list().get(0).placeholderConfirmation().reason());
    }

    @Test
    @DisplayName("a withdrawal template without placeholders needs no reason")
    void withdrawalClean() throws Exception {
        String clean = "{\"modulesConsentModule\":[{\"domainName\":\"MII\",\"name\":\"W1\",\"version\":\"1.0\",\"policiesAssignedConsentPolicy\":[{\"policyKey\":\"MII;P;1\"}],"
                + "\"displayTextsConsentModule\":[{\"lang\":\"de\",\"value\":\"<p>Ich widerrufe.</p>\"}]}],"
                + "\"templatesConsentTemplate\":[{\"domainName\":\"MII\",\"name\":\"W\",\"version\":\"1.0\",\"type\":\"REVOCATION\",\"modulesAssignedConsentModule\":[{\"moduleKey\":\"MII;W1;1.0\",\"orderNumber\":0}]}]}";
        WithdrawalTemplateService.Info i = withdrawals.put("FULL", clean);
        assertTrue(i.uploaded());
        assertNull(i.placeholderConfirmation());
        assertTrue(i.placeholders().isEmpty());
    }
}
