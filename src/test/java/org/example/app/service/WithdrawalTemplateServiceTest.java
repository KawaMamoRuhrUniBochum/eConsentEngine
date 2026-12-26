package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.store.InMemoryFormVersionStore;
import org.example.app.store.InMemoryWithdrawalTemplateStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("gICS withdrawal templates: upload, check, coverage")
class WithdrawalTemplateServiceTest {

    private final InMemoryFormVersionStore forms = new InMemoryFormVersionStore();
    private final InMemoryWithdrawalTemplateStore store = new InMemoryWithdrawalTemplateStore();
    private final WithdrawalTemplateService service = new WithdrawalTemplateService(store, forms, Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), ZoneOffset.UTC));

    /** The real MII files still carry placeholders; the check is tested in PlaceholderCheckTest. */
    private WithdrawalTemplateService.Info put(String slot, String json) { return service.put(slot, json, "placeholders are checked in another test", "tester"); }

    private static String resource(String name) throws Exception {
        try (InputStream in = WithdrawalTemplateServiceTest.class.getResourceAsStream("/gics/" + name)) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A consent template with one module holding the given policies. */
    private static String consentTemplate(String... policies) {
        StringBuilder ps = new StringBuilder();
        for (String p : policies) ps.append(ps.length() == 0 ? "" : ",").append("{\"policyKey\":\"").append(p).append("\"}");
        return "{\"modulesConsentModule\":[{\"domainName\":\"MII\",\"name\":\"M1\",\"version\":\"1.0\",\"policiesAssignedConsentPolicy\":[" + ps + "]},"
                + "{\"domainName\":\"MII\",\"name\":\"Intro\",\"version\":\"1.0\"}],"
                + "\"templatesConsentTemplate\":[{\"domainName\":\"MII\",\"name\":\"T\",\"version\":\"1.0\",\"type\":\"CONSENT\",\"modulesAssignedConsentModule\":["
                + "{\"moduleKey\":\"MII;Intro;1.0\",\"orderNumber\":0},{\"moduleKey\":\"MII;M1;1.0\",\"orderNumber\":1}]}]}";
    }

    private void form(String id, FormVersionStatus status, String... policies) {
        forms.save(new FormVersion(id, "MII;T;1.0", consentTemplate(policies), "{}", status, Instant.parse("2026-12-01T00:00:00Z")));
    }

    @Test
    @DisplayName("both slots are listed, empty at first; an upload fills one slot and replaces the earlier file")
    void uploadAndReplace() throws Exception {
        assertEquals(List.of("PARTIAL", "FULL"), service.list().stream().map(WithdrawalTemplateService.Info::slot).toList());
        assertFalse(service.list().get(0).uploaded());

        WithdrawalTemplateService.Info p = put("partial", resource("teilwiderruf.json"));
        assertTrue(p.uploaded());
        assertEquals("MII;Teilwiderruf (kompatibel zu Patienteneinwilligung MII 1.7.2);1.1", p.templateKey());
        assertEquals(16, p.moduleCount());
        assertEquals(12, p.withdrawalModuleCount());
        assertEquals(Instant.parse("2026-12-21T12:00:00Z"), p.uploadedAt());
        assertEquals(64, p.sha256().length());
        assertFalse(service.list().get(1).uploaded());

        WithdrawalTemplateService.Info f = put("FULL", resource("vollwiderruf.json"));
        assertEquals(3, f.moduleCount());
        assertEquals(1, f.withdrawalModuleCount());
        assertEquals("MII;Vollständiger Widerruf (kompatibel zu Patienteneinwilligung MII 1.7.2);1.1", service.template("FULL").orElseThrow().key());

        put("PARTIAL", resource("vollwiderruf.json"));
        assertEquals(3, service.list().get(0).moduleCount(), "the new file replaced the old one");
    }

    @Test
    @DisplayName("bad files are refused with a reason and store nothing")
    void refusals() throws Exception {
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () -> put("PARTIAL", "not json"));
        assertEquals("template", e.getProblems().get(0).stage());
        assertThrows(FormCheckFailedException.class, () -> put("PARTIAL", ""));
        assertThrows(FormCheckFailedException.class, () -> put("PARTIAL", "{\"templatesConsentTemplate\":[]}"));
        assertThrows(FormCheckFailedException.class, () -> put("PARTIAL", consentTemplate("MII;P;1"))); // a consent template is not a withdrawal template
        assertThrows(NotFoundException.class, () -> put("MIDDLE", resource("teilwiderruf.json")));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("coverage: policies of active forms that no module of the partial template covers are listed")
    void coverage() throws Exception {
        form("fv-1", FormVersionStatus.ACTIVE, "MII;BIOMAT_erheben;1.1", "MII;NichtAbgedeckt;1.0");
        form("fv-2", FormVersionStatus.RETIRED, "MII;AuchNichtAbgedeckt;1.0");
        assertTrue(put("PARTIAL", resource("teilwiderruf.json")).uncovered().stream().anyMatch(u -> u.formVersionId().equals("fv-1")));
        WithdrawalTemplateService.Info p = service.list().get(0);
        assertEquals(1, p.uncovered().size(), "retired versions are not checked");
        assertEquals(List.of("MII;NichtAbgedeckt;1.0"), p.uncovered().get(0).policies());
        assertEquals(List.of(), put("FULL", resource("vollwiderruf.json")).uncovered(), "the complete template needs no coverage");
        form("fv-1", FormVersionStatus.ACTIVE, "MII;BIOMAT_erheben;1.1");
        assertEquals(List.of(), service.list().get(0).uncovered());
    }

    @Test
    @DisplayName("delete removes the slot, a second delete is a 404")
    void delete() throws Exception {
        put("FULL", resource("vollwiderruf.json"));
        service.delete("full");
        assertTrue(service.template("FULL").isEmpty());
        assertThrows(NotFoundException.class, () -> service.delete("FULL"));
    }
}
