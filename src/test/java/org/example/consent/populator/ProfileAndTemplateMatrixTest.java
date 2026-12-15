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
import org.example.tools.JsonSerializationService;
import org.example.validation.FhirValidatorService;
import org.example.validation.SnapshotGeneratorService;
import org.example.validation.ValidationSupportFactory;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Profile Version x Consent Template Matrix Tests")
class ProfileAndTemplateMatrixTest {

    private static final String PROFILE_2025 = "Profile_MII_Consent_Einwilligung_2025.json";
    private static final String PROFILE_2026 = "MII_PR_Consent_Einwilligung.json";
    private static final String GERMAN_PROFILE = "ConsentManagementConsent.json";

    private static final String TEMPLATE_1_6_D = "2023-05-12-MII-BroadConsent-1.6.d.json";
    private static final String TEMPLATE_1_7_2 = "2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json";

    private static final String MII_ANSWER_CODESYSTEM = "CodeSystem-MiiConsentAnswerCodeSystem.json";
    private static final String MII_POLICY_CODESYSTEM = "CodeSystem-MiiConsentPolicyCodeSystem.json";
    private static final String MII_VERSION_CODESYSTEM = "CodeSystem-MiiConsentVersionModuleCodeSystem.json";
    private static final String MII_POLICY_VALUESET = "ValueSet-MiiConsentPolicyValueSet.json";

    private static final String FHIR_BASE_CONSENT = "http://hl7.org/fhir/StructureDefinition/Consent";

    @ParameterizedTest(name = "{0}")
    @MethodSource("profileAndTemplateCombinations")
    @DisplayName("Should populate, validate, and serialize for any profile version and template")
    void shouldSupportAnyProfileVersionAndAnyTemplate(MatrixCase testCase) throws Exception {
        FhirContext fhirContext = FhirContext.forR4();
        IParser jsonParser = fhirContext.newJsonParser();

        // 1. Load terminologies and the specific profile version in isolation
        FhirResourceLoader resourceLoader = new FhirResourceLoader(fhirContext, jsonParser);
        resourceLoader.loadCodeSystemFromClasspath(MII_ANSWER_CODESYSTEM);
        resourceLoader.loadCodeSystemFromClasspath(MII_POLICY_CODESYSTEM);
        resourceLoader.loadCodeSystemFromClasspath(MII_VERSION_CODESYSTEM);
        resourceLoader.loadValueSetFromClasspath(MII_POLICY_VALUESET);

        StructureDefinition miiProfile = resourceLoader.loadStructureDefinitionFromClasspath(testCase.profileFile);

        ValidationSupportFactory supportFactory = new ValidationSupportFactory(
                fhirContext,
                resourceLoader.getPrePopulatedSupport()
        );
        ValidationSupportChain supportChain = supportFactory.createSupportChain();
        SnapshotGeneratingValidationSupport snapshotSupport = supportFactory.createSnapshotSupport();
        SnapshotGeneratorService snapshotService = new SnapshotGeneratorService(supportChain, snapshotSupport);

        // Load German base profile if the MII profile inherits from it
        if (!FHIR_BASE_CONSENT.equals(miiProfile.getBaseDefinition())) {
            StructureDefinition germanBase = resourceLoader.loadStructureDefinitionFromClasspath(GERMAN_PROFILE);
            StructureDefinition germanSnapshot = snapshotService.generateSnapshot(germanBase, FHIR_BASE_CONSENT);
            resourceLoader.getPrePopulatedSupport().addStructureDefinition(germanSnapshot);
        }

        StructureDefinition miiSnapshot = snapshotService.generateSnapshot(
                miiProfile,
                miiProfile.getBaseDefinition()
        );
        resourceLoader.getPrePopulatedSupport().addStructureDefinition(miiSnapshot);

        // 2. Load the consent template and verify expected key
        ConsentTemplateLoader templateLoader = new ConsentTemplateLoader();
        ExchangeFormatDefinition template = templateLoader.loadFromClasspath(testCase.templateFile);
        ConsentPopulator populator = new ConsentPopulator(template);
        Map<String, ConsentModule> moduleByKey = indexModulesByKey(template);

        assertTrue(
                populator.getAvailableTemplateKeys().contains(testCase.templateKey),
                "Template key missing: " + testCase.templateKey
        );

        List<ModuleInfo> modules = populator.getModulesForTemplate(testCase.templateKey);
        assertFalse(modules.isEmpty(), "Template must expose modules");

        // 3. Build a mixed-decision ConsentRequest using structural isIntroModule(ConsentModule)
        ConsentRequest request = new ConsentRequest();
        request.setTemplateKey(testCase.templateKey);
        request.setPatientId("Patient/test-patient-001");
        request.setOrganizationId("Organization/test-hospital-001");
        request.setConsentDate(new Date());
        request.setInstitutionName("Universitätsklinikum Bochum");
        request.setPatientName("Max Mustermann");

        int accepted = 0;
        for (ModuleInfo module : modules) {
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

        // 4. Populate, validate against the active profile version, and serialize
        Consent consent = populator.populateConsent(request, miiSnapshot);
        assertNotNull(consent);
        assertFalse(consent.getProvision().getProvision().isEmpty(), "Should build nested provisions");

        FhirValidatorService validatorService = new FhirValidatorService(fhirContext, supportChain);
        validatorService.init();
        ValidationResult result = validatorService.validate(consent);
        String errors = result.getMessages().stream()
                .filter(m -> m.getSeverity() == ResultSeverityEnum.ERROR
                        || m.getSeverity() == ResultSeverityEnum.FATAL)
                .filter(m -> !isKnownSlicingLimitation(m))
                .map(m -> m.getLocationString() + ": " + m.getMessage())
                .collect(Collectors.joining("\n"));
        assertTrue(errors.isEmpty(), "Validation failed for " + testCase + ":\n" + errors);

        String json = new JsonSerializationService(jsonParser).serialize(consent);
        assertNotNull(json);
        assertFalse(json.isEmpty());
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

    /**
     * KNOWN ISSUE (profile 1.1.0 and later): the profile slices Consent.category by "pattern @ $this", but the
     * optional slice 'templateType' only has an EXTENSIBLE binding, which the HL7 validator cannot evaluate.
     * Only this exact message is ignored. Remove this filter once the profile or the validator is fixed.
     */
    static boolean isKnownSlicingLimitation(SingleValidationMessage m) {
        return "SLICING_CANNOT_BE_EVALUATED".equals(m.getMessageId())
                && m.getMessage() != null
                && (m.getMessage().contains("Consent.category:templateType")
                || m.getMessage().contains("Consent.category:resultType"));
    }

    static Stream<MatrixCase> profileAndTemplateCombinations() {
        List<ProfileSpec> profiles = List.of(
                new ProfileSpec("Profile 2025 (v1.0.8)", PROFILE_2025),
                new ProfileSpec("Profile 2026", PROFILE_2026),
                new ProfileSpec("Profile 1.1.0 (2026-08)", "MII_PR_Consent_Einwilligung_1.1.0.json")
        );

        List<TemplateSpec> templates = List.of(
                new TemplateSpec("Template 1.6.d", TEMPLATE_1_6_D, "MII;Patienteneinwilligung MII;1.6.d"),
                new TemplateSpec("Template 1.7.2", TEMPLATE_1_7_2, "MII;Patienteneinwilligung MII mit Erweiterungsmodul PROM;1.7.b")
        );

        return profiles.stream()
                .flatMap(p -> templates.stream().map(t -> new MatrixCase(p.label, p.file, t.label, t.file, t.key)));
    }

    record ProfileSpec(String label, String file) {}
    record TemplateSpec(String label, String file, String key) {}

    static final class MatrixCase {
        final String profileLabel;
        final String profileFile;
        final String templateLabel;
        final String templateFile;
        final String templateKey;

        MatrixCase(String profileLabel, String profileFile, String templateLabel, String templateFile, String templateKey) {
            this.profileLabel = profileLabel;
            this.profileFile = profileFile;
            this.templateLabel = templateLabel;
            this.templateFile = templateFile;
            this.templateKey = templateKey;
        }

        @Override
        public String toString() {
            return profileLabel + " + " + templateLabel;
        }
    }
}