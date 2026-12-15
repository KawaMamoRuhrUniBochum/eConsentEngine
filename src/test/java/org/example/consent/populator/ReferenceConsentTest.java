package org.example.consent.populator;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ConsentModule;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.tools.FhirResourceLoader;
import org.example.validation.SnapshotGeneratorService;
import org.example.validation.ValidationSupportFactory;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.InputStream;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Compares the generated policy provisions with a reference Consent
 * (src/test/resources/referenz_consent.json, consent date 2026-03-15).
 * The reference was made from template 1.7.2 without the three PROM policies.
 * The display text is not compared: the template labels (IDAT_erheben) differ from the reference (IDAT erheben).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Policy provisions against the reference Consent")
class ReferenceConsentTest {

    private static final String TEMPLATE = "2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json";
    private static final String TEMPLATE_KEY = "MII;Patienteneinwilligung MII mit Erweiterungsmodul PROM;1.7.b";
    private static final Set<String> PROM_CODES = Set.of(
            "2.16.840.1.113883.3.1937.777.24.5.3.64",
            "2.16.840.1.113883.3.1937.777.24.5.3.65",
            "2.16.840.1.113883.3.1937.777.24.5.3.66");

    private FhirContext fhirContext;
    private StructureDefinition miiSnapshot;

    @BeforeAll
    void setUp() throws Exception {
        fhirContext = FhirContext.forR4();
        IParser parser = fhirContext.newJsonParser();
        FhirResourceLoader loader = new FhirResourceLoader(fhirContext, parser);
        StructureDefinition germanBase = loader.loadStructureDefinitionFromClasspath("ConsentManagementConsent.json");
        StructureDefinition miiProfile = loader.loadStructureDefinitionFromClasspath("MII_PR_Consent_Einwilligung.json");
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentAnswerCodeSystem.json");
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentPolicyCodeSystem.json");
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentVersionModuleCodeSystem.json");
        loader.loadValueSetFromClasspath("ValueSet-MiiConsentPolicyValueSet.json");
        ValidationSupportFactory factory = new ValidationSupportFactory(fhirContext, loader.getPrePopulatedSupport());
        SnapshotGeneratingValidationSupport snapshotSupport = factory.createSnapshotSupport();
        SnapshotGeneratorService snapshots = new SnapshotGeneratorService(factory.createSupportChain(), snapshotSupport);
        loader.getPrePopulatedSupport().addStructureDefinition(
                snapshots.generateSnapshot(germanBase, "http://hl7.org/fhir/StructureDefinition/Consent"));
        miiSnapshot = snapshots.generateSnapshot(miiProfile, miiProfile.getBaseDefinition());
        loader.getPrePopulatedSupport().addStructureDefinition(miiSnapshot);
    }

    private record Entry(Consent.ConsentProvisionType type, String period) { }

    private static Map<String, Entry> entries(Consent consent) {
        Map<String, Entry> map = new TreeMap<>();
        for (Consent.ProvisionComponent p : consent.getProvision().getProvision()) {
            assertEquals(1, p.getCode().size(), "exactly one code per provision");
            var coding = p.getCodeFirstRep().getCodingFirstRep();
            Entry previous = map.put(coding.getCode(), new Entry(p.getType(),
                    p.getPeriod().getStartElement().getValueAsString() + ".." + p.getPeriod().getEndElement().getValueAsString()));
            assertNull(previous, "code appears twice: " + coding.getCode());
        }
        return map;
    }

    @Test
    @DisplayName("every policy of the reference has the same code, decision and dates")
    void matchesReference() throws Exception {
        ExchangeFormatDefinition template = new ConsentTemplateLoader().loadFromClasspath(TEMPLATE);
        ConsentPopulator populator = new ConsentPopulator(template);

        Map<String, ConsentModule> moduleByKey = new HashMap<>();
        for (ConsentModule m : template.getModulesConsentModule()) {
            moduleByKey.put(m.getDomainName() + ";" + m.getName() + ";" + m.getVersion(), m);
        }

        ConsentRequest request = new ConsentRequest();
        request.setTemplateKey(TEMPLATE_KEY);
        request.setPatientId("Patient/3d7a4b03-79e0-4d37-9036-36c9285fecd6");
        request.setOrganizationId("Organization/hospital-123");
        request.setConsentDate(Date.from(Instant.parse("2026-03-15T12:00:00Z")));
        for (ModuleInfo info : populator.getModulesForTemplate(TEMPLATE_KEY)) {
            if (ModuleTypeDetector.isIntroModule(moduleByKey.get(info.getModuleKey()))) continue;
            ModuleDecision d = new ModuleDecision();
            d.setModuleKey(info.getModuleKey());
            d.setModuleName(info.getModuleName());
            d.setStatus("ACCEPTED");
            request.addModuleDecision(d);
        }

        Map<String, Entry> actual = entries(populator.populateConsent(request, miiSnapshot));

        Consent reference;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("referenz_consent.json")) {
            assertNotNull(in, "referenz_consent.json is missing in src/test/resources");
            reference = fhirContext.newJsonParser().parseResource(Consent.class, in);
        }
        Map<String, Entry> expected = entries(reference);

        assertEquals(35, expected.size());
        for (Map.Entry<String, Entry> e : expected.entrySet()) {
            assertEquals(e.getValue(), actual.get(e.getKey()), "policy " + e.getKey());
        }
        Set<String> extra = new TreeSet<>(actual.keySet());
        extra.removeAll(expected.keySet());
        assertEquals(new TreeSet<>(PROM_CODES), extra, "only the three PROM policies are extra");
    }
}
