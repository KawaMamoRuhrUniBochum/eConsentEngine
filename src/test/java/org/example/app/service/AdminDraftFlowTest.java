package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.domain.PolicyValidity;
import org.example.app.store.InMemoryFormVersionStore;
import org.example.app.store.InMemoryPolicyCatalogStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Admin: draft, validity, activation (fake engine)")
class AdminDraftFlowTest {

    private static final String KEY = "D;T;1";
    private static final String OLD = "2.16.840.1.113883.3.1937.777.24.5.3.2";
    private static final String NEW = "2.16.840.1.113883.3.1937.777.24.5.3.99";
    private static final Clock CLOCK = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.parse("2026-12-18T10:00:00Z"); }
    };

    private final FormUploadServiceTest.FakeRuntime runtime = new FormUploadServiceTest.FakeRuntime();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService versions =
            new FormVersionService(new InMemoryFormVersionStore(), CLOCK, () -> "v" + ids.incrementAndGet());
    private final PolicyCatalogService catalog = new PolicyCatalogService(new InMemoryPolicyCatalogStore(), CLOCK);
    private final FormUploadService service = new FormUploadService(versions, runtime, CLOCK,
            json -> List.of(KEY),
            (json, key) -> List.of(
                    new TemplatePolicyScanner.TemplatePolicy(OLD, "IDAT erheben", List.of("Mod A")),
                    new TemplatePolicyScanner.TemplatePolicy(NEW, "Neue Policy", List.of("Mod B"))),
            catalog);

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static final byte[] TEMPLATE = bytes("{\"template\":true}");
    private static final byte[] PROFILE = bytes("{\"resourceType\":\"StructureDefinition\"}");

    private FormVersion draftWithOldKnown() {
        catalog.put(OLD, "IDAT erheben", 30, true);
        return service.createDraft(TEMPLATE, PROFILE, null).version();
    }

    @Test
    @DisplayName("a draft lists every policy; known ones come from the catalog, unknown ones are MISSING")
    void draftMarksMissing() {
        FormVersion d = draftWithOldKnown();
        assertEquals(FormVersionStatus.DRAFT, d.getStatus());
        assertEquals(2, d.getValidity().size());
        assertEquals(PolicyValidity.CATALOG, d.getValidity().get(0).source());
        assertEquals(30, d.getValidity().get(0).durationYears());
        assertEquals(PolicyValidity.MISSING, d.getValidity().get(1).source());
        assertNull(d.getValidity().get(1).durationYears());
        assertEquals(1, d.missingValidity().size());
        assertEquals(List.of("Mod B"), d.getValidity().get(1).modules());
        assertTrue(versions.listActive().isEmpty(), "a draft is never offered to a tablet");
    }

    @Test
    @DisplayName("activation is refused while a policy has no validity, and the draft stays a draft")
    void activationBlockedWhileMissing() {
        FormVersion d = draftWithOldKnown();
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () -> service.activate(d.getId(), false, true));
        assertEquals(1, e.getProblems().size());
        assertEquals("validity", e.getProblems().get(0).stage());
        assertTrue(e.getProblems().get(0).message().contains(NEW));
        assertEquals(FormVersionStatus.DRAFT, versions.get(d.getId()).getStatus());
        assertTrue(runtime.requests.isEmpty(), "the engine is not run before the validity is complete");
    }

    @Test
    @DisplayName("after the admin enters the missing validity the draft activates, and the value is remembered in the catalog")
    void enterAndActivate() {
        FormVersion d = draftWithOldKnown();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, false, List.of(), null)));
        assertEquals(PolicyValidity.ENTERED, versions.get(d.getId()).getValidity().get(1).source());
        assertEquals(0, versions.get(d.getId()).missingValidity().size());

        UploadResult r = service.activate(d.getId(), false, true);
        assertEquals(FormVersionStatus.ACTIVE, r.version().getStatus());
        assertNotNull(r.version().getActivatedAt());
        assertEquals(2, r.dryRuns().size());
        assertEquals(1, versions.listActive().size());
        assertEquals(5, catalog.find(NEW).orElseThrow().durationYears());
        assertFalse(catalog.find(NEW).orElseThrow().inclusiveEndDay());
    }

    @Test
    @DisplayName("without 'remember' the catalog is not changed")
    void notRemembered() {
        FormVersion d = draftWithOldKnown();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, false, List.of(), null)));
        service.activate(d.getId(), false, false);
        assertTrue(catalog.find(NEW).isEmpty());
    }

    @Test
    @DisplayName("invalid values and codes of other templates are refused and nothing changes")
    void invalidEntries() {
        FormVersion d = draftWithOldKnown();
        assertThrows(IllegalArgumentException.class, () -> service.setValidity(d.getId(),
                List.of(new PolicyValidity(NEW, null, 0, true, List.of(), null))));
        assertThrows(IllegalArgumentException.class, () -> service.setValidity(d.getId(),
                List.of(new PolicyValidity(NEW, null, 151, true, List.of(), null))));
        assertThrows(IllegalArgumentException.class, () -> service.setValidity(d.getId(),
                List.of(new PolicyValidity(NEW, null, 5, null, List.of(), null))));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.setValidity(d.getId(),
                List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null),
                        new PolicyValidity("1.2.3", null, 5, true, List.of(), null))));
        assertTrue(e.getMessage().contains("1.2.3"));
        assertEquals(1, versions.get(d.getId()).missingValidity().size(), "the valid entry of a refused request is not applied");
    }

    @Test
    @DisplayName("an engine problem at activation keeps the draft and reports it")
    void engineFailureKeepsDraft() {
        FormVersion d = draftWithOldKnown();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null)));
        runtime.outcome = r -> new AssembledConsent("{\"resourceType\":\"Consent\"}", "h", false, List.of("ERROR x"));
        assertThrows(FormCheckFailedException.class, () -> service.activate(d.getId(), false, true));
        assertEquals(FormVersionStatus.DRAFT, versions.get(d.getId()).getStatus());
        assertTrue(runtime.discarded.contains(d.getId()));
        assertTrue(catalog.find(NEW).isEmpty(), "nothing is remembered from a failed activation");
    }

    @Test
    @DisplayName("changing the validity of a draft discards the engine that was built with the old values")
    void validityChangeDiscardsEngine() {
        FormVersion d = draftWithOldKnown();
        runtime.discarded.clear();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null)));
        assertTrue(runtime.discarded.contains(d.getId()));
    }

    @Test
    @DisplayName("an active version's validity cannot be changed; a copy is a new draft with the same values")
    void copyToChange() {
        FormVersion d = draftWithOldKnown();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null)));
        FormVersion active = service.activate(d.getId(), false, true).version();

        assertThrows(ConflictException.class, () -> service.setValidity(active.getId(),
                List.of(new PolicyValidity(NEW, null, 6, true, List.of(), null))));
        assertEquals(5, versions.get(active.getId()).getValidity().get(1).durationYears());

        FormVersion copy = service.copyToDraft(active.getId()).version();
        assertEquals(FormVersionStatus.DRAFT, copy.getStatus());
        assertEquals(active.getId(), copy.getCreatedFrom());
        service.setValidity(copy.getId(), List.of(new PolicyValidity(NEW, null, 6, true, List.of(), null)));
        FormVersion second = service.activate(copy.getId(), true, true).version();

        assertEquals(5, versions.get(active.getId()).getValidity().get(1).durationYears(), "the old version keeps its value");
        assertEquals(6, second.getValidity().get(1).durationYears());
        assertEquals(FormVersionStatus.RETIRED, versions.get(active.getId()).getStatus(), "retireOthers retires the previous version");
        assertEquals(List.of(second.getId()), versions.listActive().stream().map(FormVersion::getId).toList());
    }

    @Test
    @DisplayName("drafts can be deleted, active versions cannot; retired can be reactivated, drafts cannot be retired")
    void lifecycle() {
        FormVersion d = draftWithOldKnown();
        assertThrows(ConflictException.class, () -> versions.retire(d.getId()));
        assertThrows(ConflictException.class, () -> versions.reactivate(d.getId()));
        versions.deleteDraft(d.getId());
        assertThrows(NotFoundException.class, () -> versions.get(d.getId()));

        FormVersion d2 = draftWithOldKnown();
        service.setValidity(d2.getId(), List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null)));
        service.activate(d2.getId(), false, true);
        assertThrows(ConflictException.class, () -> versions.deleteDraft(d2.getId()));
        assertThrows(ConflictException.class, () -> service.activate(d2.getId(), false, true));
        versions.retire(d2.getId());
        assertTrue(versions.listActive().isEmpty());
        assertEquals(FormVersionStatus.ACTIVE, versions.reactivate(d2.getId()).getStatus());
    }

    @Test
    @DisplayName("the one-step upload is refused when a policy is not in the catalog, and names it")
    void oneStepNeedsCatalog() {
        catalog.put(OLD, null, 30, true);
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () -> service.upload(TEMPLATE, PROFILE, null));
        assertEquals("validity", e.getProblems().get(0).stage());
        assertTrue(e.getProblems().get(0).message().contains(NEW));
        assertTrue(versions.listAll().isEmpty(), "nothing stored");

        catalog.put(NEW, null, 5, true);
        UploadResult r = service.upload(TEMPLATE, PROFILE, null);
        assertEquals(2, r.version().getValidity().size());
        assertEquals(PolicyValidity.CATALOG, r.version().getValidity().get(1).source());
    }

    @Test
    @DisplayName("uploading the same files again warns about the existing version")
    void duplicateWarning() {
        FormVersion d = draftWithOldKnown();
        service.setValidity(d.getId(), List.of(new PolicyValidity(NEW, null, 5, true, List.of(), null)));
        service.activate(d.getId(), false, true);
        FormUploadService.DraftResult again = service.createDraft(TEMPLATE, PROFILE, null);
        assertEquals(1, again.warnings().size());
        assertTrue(again.warnings().get(0).contains(d.getId()));
        assertEquals(0, again.version().missingValidity().size(), "all policies are in the catalog now");
    }

    @Test
    @DisplayName("catalog: put, normalises urn:oid:, rejects bad values, import is all-or-nothing, delete")
    void catalogRules() {
        catalog.put("urn:oid:" + OLD, "x", 10, false);
        assertEquals(10, catalog.find(OLD).orElseThrow().durationYears());
        assertThrows(IllegalArgumentException.class, () -> catalog.put(OLD, null, -1, true));
        assertThrows(IllegalArgumentException.class, () -> catalog.put(" ", null, 1, true));

        org.example.consent.model.PolicyPeriod good = new org.example.consent.model.PolicyPeriod(NEW, "n", 7, true);
        org.example.consent.model.PolicyPeriod dup = new org.example.consent.model.PolicyPeriod(NEW, "n", 8, true);
        assertThrows(IllegalArgumentException.class, () -> catalog.importRules(List.of(good, dup), true));
        assertEquals(1, catalog.list().size(), "a refused import changes nothing");

        assertEquals(1, catalog.importRules(List.of(good), true));
        assertTrue(catalog.find(OLD).isEmpty(), "replace empties the catalog first");
        assertEquals(1, catalog.importRules(List.of(new org.example.consent.model.PolicyPeriod(OLD, "o", 3, true)), false));
        assertEquals(2, catalog.list().size());
        catalog.delete(OLD);
        assertThrows(NotFoundException.class, () -> catalog.delete(OLD));
    }

    @Test
    @DisplayName("the age range: optional limits, any status, a copy keeps it, wrong values are refused")
    void ageRange() {
        FormVersion d = draftWithOldKnown();
        assertNull(d.getMinAgeYears());
        assertTrue(d.fitsAge(3) && d.fitsAge(90), "no range: fits every age");
        versions.setAgeRange(d.getId(), 7, 11);
        assertEquals(7, versions.get(d.getId()).getMinAgeYears());
        assertEquals(11, versions.get(d.getId()).getMaxAgeYears());
        FormVersion v = versions.get(d.getId());
        assertFalse(v.fitsAge(6));
        assertTrue(v.fitsAge(7) && v.fitsAge(11));
        assertFalse(v.fitsAge(12));
        versions.setAgeRange(d.getId(), 18, null);
        assertTrue(versions.get(d.getId()).fitsAge(18) && versions.get(d.getId()).fitsAge(99));
        assertFalse(versions.get(d.getId()).fitsAge(17));
        assertThrows(IllegalArgumentException.class, () -> versions.setAgeRange(d.getId(), 12, 7));
        assertThrows(IllegalArgumentException.class, () -> versions.setAgeRange(d.getId(), -1, 7));
        assertThrows(IllegalArgumentException.class, () -> versions.setAgeRange(d.getId(), 0, 121));
        versions.setAgeRange(d.getId(), 7, 11);
        FormVersion copy = service.copyToDraft(d.getId()).version();
        assertEquals(7, copy.getMinAgeYears());
        assertEquals(11, copy.getMaxAgeYears());
        versions.setAgeRange(d.getId(), null, null);
        assertNull(versions.get(d.getId()).getMaxAgeYears());
    }

    @Test
    @DisplayName("who signs: PATIENT by default, any status, a copy keeps GUARDIAN")
    void signerRole() {
        FormVersion d = draftWithOldKnown();
        assertEquals(org.example.app.domain.SignerRole.PATIENT, d.getSignerRole());
        versions.setSignerRole(d.getId(), org.example.app.domain.SignerRole.GUARDIAN);
        assertTrue(versions.get(d.getId()).isGuardianForm());
        assertTrue(service.copyToDraft(d.getId()).version().isGuardianForm());
        versions.setSignerRole(d.getId(), null);
        assertFalse(versions.get(d.getId()).isGuardianForm(), "null means PATIENT");
    }
}
