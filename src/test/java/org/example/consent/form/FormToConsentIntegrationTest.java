package org.example.consent.form;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.validation.ValidationResult;
import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.consent.populator.ConsentPopulator;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.*;
import org.example.tools.FhirResourceLoader;
import org.example.validation.FhirValidatorService;
import org.example.validation.SnapshotGeneratorService;
import org.example.validation.ValidationSupportFactory;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.Base64;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real templates, real profile: template -> form -> answers -> Consent -> validation.
 * Same set-up as ConsentPopulatorTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Form definition and submission, end to end")
class FormToConsentIntegrationTest {

    private static final String GERMAN_PROFILE = "ConsentManagementConsent.json";
    private static final String MII_PROFILE = "MII_PR_Consent_Einwilligung.json";
    private static final String FHIR_BASE_CONSENT = "http://hl7.org/fhir/StructureDefinition/Consent";

    private FhirContext fhirContext;
    private StructureDefinition miiSnapshot;
    private ValidationSupportChain supportChain;
    private ConsentTemplateLoader templateLoader;

    @BeforeAll
    void setUp() throws Exception {
        fhirContext = FhirContext.forR4();
        IParser jsonParser = fhirContext.newJsonParser();
        templateLoader = new ConsentTemplateLoader();
        FhirResourceLoader resourceLoader = new FhirResourceLoader(fhirContext, jsonParser);

        StructureDefinition germanBase = resourceLoader.loadStructureDefinitionFromClasspath(GERMAN_PROFILE);
        StructureDefinition miiProfile = resourceLoader.loadStructureDefinitionFromClasspath(MII_PROFILE);
        resourceLoader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentAnswerCodeSystem.json");
        resourceLoader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentPolicyCodeSystem.json");
        resourceLoader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentVersionModuleCodeSystem.json");
        resourceLoader.loadValueSetFromClasspath("ValueSet-MiiConsentPolicyValueSet.json");

        ValidationSupportFactory factory = new ValidationSupportFactory(fhirContext, resourceLoader.getPrePopulatedSupport());
        supportChain = factory.createSupportChain();
        SnapshotGeneratingValidationSupport snapshotSupport = factory.createSnapshotSupport();
        SnapshotGeneratorService snapshots = new SnapshotGeneratorService(supportChain, snapshotSupport);

        StructureDefinition germanSnapshot = snapshots.generateSnapshot(germanBase, FHIR_BASE_CONSENT);
        resourceLoader.getPrePopulatedSupport().addStructureDefinition(germanSnapshot);
        miiSnapshot = snapshots.generateSnapshot(miiProfile, miiProfile.getBaseDefinition());
        resourceLoader.getPrePopulatedSupport().addStructureDefinition(miiSnapshot);
    }

    static Stream<String[]> templates() {
        return Stream.of(
                new String[]{"2023-05-12-MII-BroadConsent-1.6.d.json", "MII;Patienteneinwilligung MII;1.6.d"},
                new String[]{"2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json",
                        "MII;Patienteneinwilligung MII mit Erweiterungsmodul PROM;1.7.b"});
    }

    private FormDefinition form(ConsentPopulator populator, String key) {
        ConsentRequest textContext = new ConsentRequest();
        textContext.setInstitutionName("Universitaetsklinikum Testhausen");
        return populator.buildFormDefinition(key, miiSnapshot, textContext);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    @DisplayName("the form has one block per assigned module, 6 info blocks, readable text")
    void formMatchesTemplate(String file, String key) throws Exception {
        ExchangeFormatDefinition template = templateLoader.loadFromClasspath(file);
        ConsentPopulator populator = new ConsentPopulator(template);
        FormDefinition form = form(populator, key);

        assertEquals(populator.getModulesForTemplate(key).size(), form.getBlocks().size());
        assertEquals(6, form.getBlocks().stream().filter(b -> b.getType() == BlockType.INFO).count());
        assertFalse(form.questions().isEmpty());
        for (FormBlock b : form.getBlocks()) {
            assertFalse(b.getTitleHtml().isBlank() && b.getTextHtml().isBlank(),
                    "empty title and text in " + b.getModuleKey());
            assertFalse(b.getTitleHtml().contains("[") || b.getTextHtml().contains("["),
                    "unresolved placeholder in " + b.getModuleKey());
            assertTrue(b.getOrderNumber() >= 0);
        }
        for (int i = 1; i < form.getBlocks().size(); i++) {
            assertTrue(form.getBlocks().get(i - 1).getOrderNumber() <= form.getBlocks().get(i).getOrderNumber());
        }
        assertTrue(form.getBlocks().stream().anyMatch(b -> b.getTextHtml().contains("Universitaetsklinikum Testhausen")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    @DisplayName("answers from the form produce a valid Consent")
    void answersProduceValidConsent(String file, String key) throws Exception {
        ExchangeFormatDefinition template = templateLoader.loadFromClasspath(file);
        ConsentPopulator populator = new ConsentPopulator(template);
        FormDefinition form = form(populator, key);

        TabletSubmission submission = new TabletSubmission();
        submission.setIdempotencyKey("it-1");
        for (FormBlock q : form.questions()) submission.getAnswers().put(q.getModuleKey(), Answer.YES);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Max Mustermann");
        sp.setFormat("png");
        sp.setImageBase64(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
        submission.setSignature(sp);
        Instant signedAt = Instant.now().minusSeconds(5);
        submission.setSignedAt(signedAt);

        SessionContext session = new SessionContext("Patient/123456", "Organization/hospital-123")
                .institutionName("Universitaetsklinikum Testhausen");
        ConsentRequest request = new SubmissionMapper().toRequest(form, session, submission);
        Consent consent = populator.populateConsent(request, miiSnapshot);

        assertEquals(java.util.Date.from(signedAt), consent.getDateTime());
        assertFalse(consent.getProvision().getProvision().isEmpty());
        for (Consent.ProvisionComponent p : consent.getProvision().getProvision()) {
            assertEquals(Consent.ConsentProvisionType.PERMIT, p.getType());
        }

        ValidationResult result = new FhirValidatorService(fhirContext, supportChain).validate(consent);
        assertTrue(result.isSuccessful(), "validation: " + result.getMessages());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    @DisplayName("the stored narrative contains every word the patient saw on the form, with YES and NO answers")
    void narrativeContainsFormText(String file, String key) throws Exception {
        ExchangeFormatDefinition template = templateLoader.loadFromClasspath(file);
        ConsentPopulator populator = new ConsentPopulator(template);
        FormDefinition form = form(populator, key);

        TabletSubmission submission = new TabletSubmission();
        submission.setIdempotencyKey("it-narrative");
        boolean yes = true;
        for (FormBlock q : form.questions()) {
            // first (mandatory) question must be YES, then alternate, so declined modules are covered
            submission.getAnswers().put(q.getModuleKey(), q.isMandatory() || yes ? Answer.YES : Answer.NO);
            yes = !yes;
        }
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Max Mustermann");
        sp.setFormat("png");
        sp.setImageBase64(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
        submission.setSignature(sp);
        submission.setSignedAt(Instant.now().minusSeconds(5));

        SessionContext session = new SessionContext("Patient/123456", "Organization/hospital-123")
                .institutionName("Universitaetsklinikum Testhausen");
        Consent consent = populator.populateConsent(new SubmissionMapper().toRequest(form, session, submission), miiSnapshot);

        String narrative = plain(consent.getText().getDivAsString());
        for (FormBlock b : form.getBlocks()) {
            assertTrue(narrative.contains(plain(b.getTitleHtml())), "title missing in narrative: " + b.getModuleKey());
            assertTrue(narrative.contains(plain(b.getTextHtml())), "text differs in narrative: " + b.getModuleKey());
        }
    }

    private static String plain(String html) {
        return org.jsoup.Jsoup.parse(html == null ? "" : html).text().replaceAll("\\s+", " ").trim();
    }
}
