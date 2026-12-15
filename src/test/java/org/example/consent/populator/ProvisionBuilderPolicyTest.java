package org.example.consent.populator;

import org.example.consent.model.*;
import org.hl7.fhir.r4.model.Consent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("ProvisionBuilder: one provision per policy")
class ProvisionBuilderPolicyTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final String SYSTEM = "urn:oid:2.16.840.1.113883.3.1937.777.24.5.3";
    private static final String CODE_A = "2.16.840.1.113883.3.1937.777.24.5.3.2";   // 30 years
    private static final String CODE_B = "2.16.840.1.113883.3.1937.777.24.5.3.6";   // 5 years
    private static final String CODE_C = "2.16.840.1.113883.3.1937.777.24.5.3.7";   // 30 years
    private static final String TEMPLATE_KEY = "D;T;1";
    private static final Date CONSENT_DATE = Date.from(LocalDate.of(2026, 3, 15).atTime(10, 0).atZone(BERLIN).toInstant());

    private final PolicyPeriodRegistry rules = PolicyPeriodRegistry.of(List.of(
            new PolicyPeriod(CODE_A, "A", 30, true),
            new PolicyPeriod(CODE_B, "B", 5, true),
            new PolicyPeriod(CODE_C, "C", 30, true)));

    // ---- fixture helpers ----

    private static ConsentPolicy policy(String name, String code, String label) {
        ConsentPolicy p = new ConsentPolicy();
        p.setDomainName("D");
        p.setName(name);
        p.setVersion("1");
        p.setLabel(label);
        p.setExternProperties(code == null ? null : "fhirPolicyCode=" + code);
        return p;
    }

    private static ConsentModule module(String name, String... policyNames) {
        ConsentModule m = new ConsentModule();
        m.setDomainName("D");
        m.setName(name);
        m.setVersion("1");
        List<PolicyAssignment> list = new ArrayList<>();
        for (String pn : policyNames) {
            PolicyAssignment pa = new PolicyAssignment();
            pa.setPolicyKey("D;" + pn + ";1");
            list.add(pa);
        }
        m.setPoliciesAssignedConsentPolicy(list);
        return m;
    }

    private static ModuleAssignment assign(String name, int order) {
        ModuleAssignment a = new ModuleAssignment();
        a.setModuleKey("D;" + name + ";1");
        a.setOrderNumber(order);
        return a;
    }

    private static class Fixture {
        final ConsentTemplate template = new ConsentTemplate();
        final Map<String, ConsentPolicy> policies = new HashMap<>();
        final Map<String, ConsentModule> modules = new HashMap<>();

        Fixture() {
            template.setDomainName("D");
            template.setName("T");
            template.setVersion("1");
            template.setModulesAssignedConsentModule(new ArrayList<>());
        }

        Fixture policy(ConsentPolicy p) { policies.put("D;" + p.getName() + ";1", p); return this; }

        Fixture module(ConsentModule m, int order) {
            modules.put("D;" + m.getName() + ";1", m);
            template.getModulesAssignedConsentModule().add(assign(m.getName(), order));
            return this;
        }

        ModuleResolver resolver() {
            return new ModuleResolver(policies, modules, Map.of(TEMPLATE_KEY, template));
        }
    }

    /** M1 has two policies with different durations (A 30y, B 5y), M2 has one (C 30y), I is an intro. */
    private Fixture standard() {
        return new Fixture()
                .policy(policy("PA", CODE_A, "Policy A"))
                .policy(policy("PB", CODE_B, "Policy B"))
                .policy(policy("PC", CODE_C, "Policy C"))
                .module(module("Intro"), 0)
                .module(module("M1", "PA", "PB"), 1)
                .module(module("M2", "PC"), 2);
    }

    private static ConsentRequest request(String... keyAndStatus) {
        ConsentRequest r = new ConsentRequest();
        for (int i = 0; i < keyAndStatus.length; i += 2) {
            ModuleDecision d = new ModuleDecision();
            d.setModuleKey("D;" + keyAndStatus[i] + ";1");
            d.setStatus(keyAndStatus[i + 1]);
            r.addModuleDecision(d);
        }
        return r;
    }

    private Consent.ProvisionComponent build(Fixture f, ConsentRequest r, PolicyPeriodRegistry registry) {
        TemplateConfiguration config = new TemplateConfiguration(
                "57016-8", "http://loinc.org", "Privacy consent",
                "http://terminology.hl7.org/CodeSystem/v3-ActCode", "OPTIN", "Opt-in",
                "P30Y", "http://terminology.hl7.org/CodeSystem/consentscope", "research", "Research",
                "http://example.org/profile", "2.16.840.1.113883.3.1937.777.24.2.184", SYSTEM,
                null, null, f.template);
        return new ProvisionBuilder(f.resolver(), new PeriodCalculator(BERLIN), registry)
                .buildProvisions(f.template, r, config, CONSENT_DATE);
    }

    private static Consent.ProvisionComponent byCode(Consent.ProvisionComponent main, String code) {
        return main.getProvision().stream()
                .filter(p -> code.equals(p.getCodeFirstRep().getCodingFirstRep().getCode()))
                .findFirst().orElseThrow(() -> new AssertionError("no provision for " + code));
    }

    private static String period(Consent.ProvisionComponent p) {
        return p.getPeriod().getStartElement().getValueAsString() + ".." + p.getPeriod().getEndElement().getValueAsString();
    }

    // ---- tests ----

    @Test
    @DisplayName("three policies in two modules give three nested provisions, each with exactly one code")
    void onePerPolicy() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), rules);
        assertEquals(3, main.getProvision().size());
        for (Consent.ProvisionComponent p : main.getProvision()) {
            assertEquals(1, p.getCode().size());
            assertEquals(1, p.getCodeFirstRep().getCoding().size());
        }
    }

    @Test
    @DisplayName("each policy has its own period from its rule, also within one module")
    void ownPeriods() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), rules);
        assertEquals("2026-03-15..2056-03-14", period(byCode(main, CODE_A)));
        assertEquals("2026-03-15..2031-03-14", period(byCode(main, CODE_B)));
        assertEquals("2026-03-15..2056-03-14", period(byCode(main, CODE_C)));
    }

    @Test
    @DisplayName("the decision of the module is copied to every policy of that module")
    void decisionInherited() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "DECLINED", "M2", "ACCEPTED"), rules);
        assertEquals(Consent.ConsentProvisionType.DENY, byCode(main, CODE_A).getType());
        assertEquals(Consent.ConsentProvisionType.DENY, byCode(main, CODE_B).getType());
        assertEquals(Consent.ConsentProvisionType.PERMIT, byCode(main, CODE_C).getType());
        // a declined policy still carries its own period
        assertEquals("2026-03-15..2031-03-14", period(byCode(main, CODE_B)));
    }

    @Test
    @DisplayName("a module without a decision is denied")
    void noDecisionIsDeny() {
        Consent.ProvisionComponent main = build(standard(), request("M2", "ACCEPTED"), rules);
        assertEquals(Consent.ConsentProvisionType.DENY, byCode(main, CODE_A).getType());
        assertEquals(Consent.ConsentProvisionType.DENY, byCode(main, CODE_B).getType());
        assertEquals(Consent.ConsentProvisionType.PERMIT, byCode(main, CODE_C).getType());
    }

    @Test
    @DisplayName("coding uses the policy value set as system and the policy label as display")
    void coding() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), rules);
        assertEquals(SYSTEM, byCode(main, CODE_A).getCodeFirstRep().getCodingFirstRep().getSystem());
        assertEquals("Policy A", byCode(main, CODE_A).getCodeFirstRep().getCodingFirstRep().getDisplay());
    }

    @Test
    @DisplayName("intro modules create no provision")
    void introSkipped() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), rules);
        assertEquals(3, main.getProvision().size());
    }

    @Test
    @DisplayName("the main provision keeps the template-level period (30 years from the consent date)")
    void mainPeriodUnchanged() {
        Consent.ProvisionComponent main = build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), rules);
        assertEquals(Consent.ConsentProvisionType.DENY, main.getType());
        assertTrue(main.getPeriod().getStartElement().getValueAsString().startsWith("2026-03-15"));
        assertTrue(main.getPeriod().getEndElement().getValueAsString().startsWith("2056-03-15"));
    }

    @Test
    @DisplayName("a policy code without a rule stops the build and names the code")
    void missingRule() {
        PolicyPeriodRegistry withoutB = PolicyPeriodRegistry.of(List.of(
                new PolicyPeriod(CODE_A, "A", 30, true), new PolicyPeriod(CODE_C, "C", 30, true)));
        MissingPolicyPeriodException e = assertThrows(MissingPolicyPeriodException.class,
                () -> build(standard(), request("M1", "ACCEPTED", "M2", "ACCEPTED"), withoutB));
        assertEquals(CODE_B, e.getPolicyCode());
        assertTrue(e.getMessage().contains("M1"));
    }

    @Test
    @DisplayName("the same policy code in two modules stops the build")
    void duplicateCodeInTemplate() {
        Fixture f = standard()
                .policy(policy("PA2", CODE_A, "Policy A again"))
                .module(module("M3", "PA2"), 3);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> build(f, request("M1", "ACCEPTED", "M2", "ACCEPTED", "M3", "DECLINED"), rules));
        assertTrue(e.getMessage().contains(CODE_A));
    }

    @Test
    @DisplayName("a policy without a FHIR code is skipped, the others are kept")
    void policyWithoutCodeSkipped() {
        Fixture f = new Fixture()
                .policy(policy("PA", CODE_A, "Policy A"))
                .policy(policy("PX", null, "No code"))
                .module(module("M1", "PA", "PX"), 1);
        Consent.ProvisionComponent main = build(f, request("M1", "ACCEPTED"), rules);
        assertEquals(1, main.getProvision().size());
    }

    @Test
    @DisplayName("a missing rule registry is rejected")
    void registryRequired() {
        assertThrows(IllegalArgumentException.class,
                () -> new ProvisionBuilder(standard().resolver(), new PeriodCalculator(BERLIN), null));
    }
}
