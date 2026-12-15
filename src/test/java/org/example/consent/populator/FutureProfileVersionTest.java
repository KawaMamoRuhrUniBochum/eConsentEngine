package org.example.consent.populator;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ConsentModule;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.tools.FhirResourceLoader;
import org.example.validation.FhirValidatorService;
import org.example.validation.SnapshotGeneratorService;
import org.example.validation.ValidationSupportFactory;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.ElementDefinition;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Readiness tests for profile versions that do not exist yet (e.g. a 2027 release).
 *
 * 1. A simulated "2027" profile: the newest known profile with a new version number.
 * 2. A simulated "2027" profile that pins a DIFFERENT MII category code system. This proves the
 *    engine follows the profile instead of hardcoded values.
 * 3. Drop-in: every *.json in src/test/resources/profiles/ is tested against every template.
 *    When the real 2027 profile is published, copy it there and it is tested automatically.
 */
@DisplayName("Future profile version readiness (2027)")
class FutureProfileVersionTest {

    /** Newest real profile in src/main/resources (adjust to your file name). */
    private static final String LATEST_PROFILE = "MII_PR_Consent_Einwilligung_1.1.0.json";
    private static final String GERMAN_PROFILE = "ConsentManagementConsent.json";
    private static final String FHIR_BASE_CONSENT = "http://hl7.org/fhir/StructureDefinition/Consent";

    private static final String MII_ANSWER_CODESYSTEM = "CodeSystem-MiiConsentAnswerCodeSystem.json";
    private static final String MII_POLICY_CODESYSTEM = "CodeSystem-MiiConsentPolicyCodeSystem.json";
    private static final String MII_VERSION_CODESYSTEM = "CodeSystem-MiiConsentVersionModuleCodeSystem.json";
    private static final String MII_POLICY_VALUESET = "ValueSet-MiiConsentPolicyValueSet.json";

    private static final String MII_CATEGORY_CODE = "2.16.840.1.113883.3.1937.777.24.2.184";
    private static final String FUTURE_CATEGORY_SYSTEM = "https://example.org/fhir/CodeSystem/mii-cs-consent-2027-category";

    private static final Path DROP_IN_DIR = Path.of("src", "test", "resources", "profiles");

    private static final List<TemplateSpec> TEMPLATES = List.of(
            new TemplateSpec("Template 1.6.d", "2023-05-12-MII-BroadConsent-1.6.d.json",
                    "MII;Patienteneinwilligung MII;1.6.d"),
            new TemplateSpec("Template 1.7.2", "2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json",
                    "MII;Patienteneinwilligung MII mit Erweiterungsmodul PROM;1.7.b"));

    // ------------------------------------------------------------------------------------------
    // 1. Version number only
    // ------------------------------------------------------------------------------------------

    @Test
    @DisplayName("A profile with a new version number (2027.0.0) is accepted for all templates")
    void shouldAcceptNewVersionNumber() throws Exception {
        for (TemplateSpec template : TEMPLATES) {
            Outcome outcome = run(loader -> simulated2027(loader, false), template);
            assertEquals("", outcome.errors, "Validation errors for simulated 2027 + " + template.label);
        }
    }

    // ------------------------------------------------------------------------------------------
    // 2. Profile pins a different MII category system
    // ------------------------------------------------------------------------------------------

    @Test
    @DisplayName("A profile with a NEW canonical URL is referenced in meta.profile")
    void shouldReferenceProfileWithNewCanonicalUrl() throws Exception {
        for (TemplateSpec template : TEMPLATES) {
            // run(...) asserts that meta.profile references the loaded profile's URL
            Outcome outcome = run(loader -> {
                StructureDefinition p = simulated2027(loader, false);
                p.setUrl("https://www.medizininformatik-initiative.de/fhir/modul-consent/StructureDefinition/mii-pr-consent-einwilligung-2027");
                return p;
            }, template);
            assertEquals("", outcome.errors, "Validation errors for new-URL 2027 + " + template.label);
        }
    }

    @Test
    @DisplayName("The engine follows the category system pinned by the profile, not a hardcoded one")
    void shouldFollowCategorySystemPinnedByProfile() throws Exception {
        for (TemplateSpec template : TEMPLATES) {
            Outcome outcome = run(loader -> simulated2027(loader, true), template);

            boolean usesProfileSystem = outcome.consent.getCategory().stream()
                    .flatMap(c -> c.getCoding().stream())
                    .anyMatch(c -> FUTURE_CATEGORY_SYSTEM.equals(c.getSystem())
                            && MII_CATEGORY_CODE.equals(c.getCode()));
            assertTrue(usesProfileSystem,
                    "MII category must use the system pinned by the profile (" + FUTURE_CATEGORY_SYSTEM + ") for "
                            + template.label + ", but categories were: " + describeCategories(outcome.consent));

            assertEquals("", outcome.errors, "Validation errors for modified 2027 + " + template.label);
        }
    }

    // ------------------------------------------------------------------------------------------
    // 3. Drop-in directory
    // ------------------------------------------------------------------------------------------

    @TestFactory
    @DisplayName("Every profile in src/test/resources/profiles works with every template")
    Stream<DynamicTest> shouldSupportEveryDroppedInProfile() throws IOException {
        if (!Files.isDirectory(DROP_IN_DIR)) {
            return Stream.empty();
        }
        List<String> files;
        try (Stream<Path> listing = Files.list(DROP_IN_DIR)) {
            files = listing.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".json"))
                    .sorted()
                    .toList();
        }

        List<DynamicTest> tests = new ArrayList<>();
        for (String file : files) {
            for (TemplateSpec template : TEMPLATES) {
                tests.add(DynamicTest.dynamicTest(file + " + " + template.label, () -> {
                    Outcome outcome = run(loader -> loader.loadStructureDefinitionFromClasspath("profiles/" + file),
                            template);
                    assertEquals("", outcome.errors, "Validation errors for " + file + " + " + template.label);
                }));
            }
        }
        return tests.stream();
    }

    // ------------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------------

    /** Builds a copy of the newest profile that looks like a 2027 release. */
    private static StructureDefinition simulated2027(FhirResourceLoader loader, boolean changeCategorySystem)
            throws Exception {
        StructureDefinition profile = loader.loadStructureDefinitionFromClasspath(LATEST_PROFILE);

        // Force snapshot regeneration so that changes to the differential take effect
        profile.setSnapshot(null);
        profile.setVersion("2027.0.0");
        profile.setDate(new Date());

        if (changeCategorySystem) {
            boolean changed = false;
            for (ElementDefinition element : profile.getDifferential().getElement()) {
                if ("Consent.category".equals(element.getPath()) && "mii".equals(element.getSliceName())) {
                    element.setPattern(new CodeableConcept()
                            .addCoding(new Coding(FUTURE_CATEGORY_SYSTEM, MII_CATEGORY_CODE, null)));
                    changed = true;
                }
            }
            assertTrue(changed, "Could not find slice 'mii' on Consent.category in " + LATEST_PROFILE);
        }
        return profile;
    }

    private static Map<String, ConsentModule> indexModulesByKey(ExchangeFormatDefinition template) {
        if (template == null || template.getModulesConsentModule() == null) {
            return Collections.emptyMap();
        }
        return template.getModulesConsentModule().stream()
                .collect(Collectors.toMap(
                        m -> m.getDomainName() + ";" + m.getName() + ";" + m.getVersion(),
                        m -> m,
                        (a, b) -> a
                ));
    }

    private static Outcome run(ProfileProvider profileProvider,
                               TemplateSpec template) throws Exception {
        FhirContext fhirContext = FhirContext.forR4();
        IParser jsonParser = fhirContext.newJsonParser();

        FhirResourceLoader resourceLoader = new FhirResourceLoader(fhirContext, jsonParser);
        resourceLoader.loadCodeSystemFromClasspath(MII_ANSWER_CODESYSTEM);
        resourceLoader.loadCodeSystemFromClasspath(MII_POLICY_CODESYSTEM);
        resourceLoader.loadCodeSystemFromClasspath(MII_VERSION_CODESYSTEM);
        resourceLoader.loadValueSetFromClasspath(MII_POLICY_VALUESET);

        StructureDefinition miiProfile = profileProvider.load(resourceLoader);

        ValidationSupportFactory supportFactory = new ValidationSupportFactory(
                fhirContext, resourceLoader.getPrePopulatedSupport());
        ValidationSupportChain supportChain = supportFactory.createSupportChain();
        SnapshotGeneratingValidationSupport snapshotSupport = supportFactory.createSnapshotSupport();
        SnapshotGeneratorService snapshotService = new SnapshotGeneratorService(supportChain, snapshotSupport);

        if (!FHIR_BASE_CONSENT.equals(miiProfile.getBaseDefinition())) {
            StructureDefinition germanBase = resourceLoader.loadStructureDefinitionFromClasspath(GERMAN_PROFILE);
            StructureDefinition germanSnapshot = snapshotService.generateSnapshot(germanBase, FHIR_BASE_CONSENT);
            resourceLoader.getPrePopulatedSupport().addStructureDefinition(germanSnapshot);
        }

        StructureDefinition miiSnapshot = snapshotService.generateSnapshot(miiProfile, miiProfile.getBaseDefinition());
        resourceLoader.getPrePopulatedSupport().addStructureDefinition(miiSnapshot);

        ConsentTemplateLoader templateLoader = new ConsentTemplateLoader();
        ExchangeFormatDefinition templateDefinition = templateLoader.loadFromClasspath(template.file);
        ConsentPopulator populator = new ConsentPopulator(templateDefinition);
        Map<String, ConsentModule> moduleByKey = indexModulesByKey(templateDefinition);
        assertTrue(populator.getAvailableTemplateKeys().contains(template.key),
                "Template key missing: " + template.key);

        ConsentRequest request = new ConsentRequest();
        request.setTemplateKey(template.key);
        request.setPatientId("Patient/test-patient-001");
        request.setOrganizationId("Organization/test-hospital-001");
        request.setConsentDate(new Date());
        request.setInstitutionName("Universitätsklinikum Bochum");
        request.setPatientName("Max Mustermann");

        int accepted = 0;
        for (ModuleInfo module : populator.getModulesForTemplate(template.key)) {
            if (ModuleTypeDetector.isIntroModule(moduleByKey.get(module.getModuleKey()))) {
                continue;
            }
            ModuleDecision decision = new ModuleDecision();
            decision.setModuleKey(module.getModuleKey());
            decision.setModuleName(module.getModuleName());
            if (accepted < 2) {
                decision.setStatus("ACCEPTED");
                decision.setProvisionType("permit");
                accepted++;
            } else {
                decision.setStatus("DECLINED");
                decision.setProvisionType("deny");
            }
            request.addModuleDecision(decision);
        }

        Consent consent = populator.populateConsent(request, miiSnapshot);
        assertNotNull(consent);

        // The Consent must claim the profile that was actually loaded and validated against.
        // Otherwise a profile with a new canonical URL would be silently skipped by the validator.
        String expectedProfile = miiSnapshot.getUrl();
        boolean claimsLoadedProfile = consent.getMeta().getProfile().stream()
                .anyMatch(p -> p.getValue().equals(expectedProfile)
                        || p.getValue().startsWith(expectedProfile + "|"));
        assertTrue(claimsLoadedProfile,
                "meta.profile " + consent.getMeta().getProfile().stream().map(p -> p.getValue()).toList()
                        + " does not reference the loaded profile " + expectedProfile);

        FhirValidatorService validatorService = new FhirValidatorService(fhirContext, supportChain);
        validatorService.init();
        ValidationResult result = validatorService.validate(consent);

        String errors = result.getMessages().stream()
                .filter(m -> m.getSeverity() == ResultSeverityEnum.ERROR
                        || m.getSeverity() == ResultSeverityEnum.FATAL)
                .filter(m -> !isKnownSlicingLimitation(m))
                .map(m -> m.getLocationString() + ": " + m.getMessage())
                .collect(Collectors.joining("\n"));

        return new Outcome(consent, errors);
    }

    /**
     * KNOWN ISSUE (profile 1.1.0 and later): the profile slices Consent.category by "pattern @ $this", but the
     * optional slice 'templateType' only has an EXTENSIBLE binding. The HL7 validator cannot evaluate that
     * discriminator and reports SLICING_CANNOT_BE_EVALUATED for every category, even for correct Consents.
     * Only this exact message is ignored. Remove this filter once the profile or the validator is fixed.
     */
    private static boolean isKnownSlicingLimitation(SingleValidationMessage m) {
        return "SLICING_CANNOT_BE_EVALUATED".equals(m.getMessageId())
                && m.getMessage() != null
                && (m.getMessage().contains("Consent.category:templateType")
                || m.getMessage().contains("Consent.category:resultType"));
    }

    private static String describeCategories(Consent consent) {
        return consent.getCategory().stream()
                .flatMap(c -> c.getCoding().stream())
                .map(c -> c.getSystem() + "#" + c.getCode())
                .collect(Collectors.joining(", "));
    }

    private record TemplateSpec(String label, String file, String key) {}

    private record Outcome(Consent consent, String errors) {}

    @FunctionalInterface
    private interface ProfileProvider {
        StructureDefinition load(FhirResourceLoader loader) throws Exception;
    }
}