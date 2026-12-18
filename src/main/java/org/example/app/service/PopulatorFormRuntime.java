package org.example.app.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import org.example.app.domain.FormVersion;
import org.example.consent.form.FormDefinition;
import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.consent.populator.ConsentPopulator;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.config.FhirConsentConfig;
import org.example.consent.populator.PolicyPeriodLoader;
import org.example.consent.populator.PolicyPeriodRegistry;
import org.example.consent.model.PolicyPeriod;
import org.example.app.domain.PolicyValidity;
import org.example.consent.submission.SessionContext;
import org.example.tools.FhirResourceLoader;
import org.example.validation.FhirValidatorService;
import org.example.validation.SnapshotGeneratorService;
import org.example.validation.ValidationSupportFactory;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The real engine behind FormRuntime: ConsentPopulator plus the FHIR validator.
 * Builds one engine per form version on first use and keeps it (the profile snapshot is expensive).
 * Set-up is the same as in ConsentPopulatorTest.
 */
public class PopulatorFormRuntime implements FormRuntime {

    private static final Logger logger = LoggerFactory.getLogger(PopulatorFormRuntime.class);

    private static final String GERMAN_PROFILE = "ConsentManagementConsent.json";
    private static final String FHIR_BASE_CONSENT = "http://hl7.org/fhir/StructureDefinition/Consent";
    private static final int MAX_MESSAGES = 200;

    private final FhirContext fhirContext = FhirContext.forR4();
    private final Map<String, Engine> engines = new ConcurrentHashMap<>();

    private static final class Engine {
        final ConsentPopulator populator;
        final StructureDefinition miiSnapshot;
        final FhirValidatorService validator;

        Engine(ConsentPopulator populator, StructureDefinition miiSnapshot, FhirValidatorService validator) {
            this.populator = populator;
            this.miiSnapshot = miiSnapshot;
            this.validator = validator;
        }
    }

    @Override
    public FormDefinition formFor(FormVersion version, SessionContext context) {
        Engine engine = engine(version);
        ConsentRequest textContext = new ConsentRequest();
        if (context != null && context.getInstitutionName() != null) {
            textContext.setInstitutionName(context.getInstitutionName());
        }
        synchronized (engine) {
            return engine.populator.buildFormDefinition(version.getTemplateKey(), engine.miiSnapshot, textContext);
        }
    }

    @Override
    public AssembledConsent assemble(FormVersion version, ConsentRequest request) {
        Engine engine = engine(version);

        Consent consent;
        synchronized (engine) { // the populator's thread safety is not verified
            consent = engine.populator.populateConsent(request, engine.miiSnapshot);
        }
        ValidationResult result = engine.validator.validate(consent);

        List<String> messages = new ArrayList<>();
        boolean valid = true;
        for (SingleValidationMessage m : result.getMessages()) {
            if (m.getSeverity() == ResultSeverityEnum.INFORMATION) continue;
            boolean error = m.getSeverity() == ResultSeverityEnum.ERROR || m.getSeverity() == ResultSeverityEnum.FATAL;
            if (error && isKnownSlicingLimitation(m)) continue; // see below
            if (error) valid = false;
            if (messages.size() < MAX_MESSAGES) {
                messages.add(m.getSeverity() + " " + m.getLocationString() + ": " + m.getMessage());
            }
        }

        IParser parser = fhirContext.newJsonParser();
        String json = parser.encodeResourceToString(consent);
        String text = consent.hasText() ? consent.getText().getDivAsString() : "";
        return new AssembledConsent(json, sha256(text), valid, messages, text.isEmpty() ? null : text);
    }

    /**
     * KNOWN ISSUE (profile 1.1.0 and later): the profile slices Consent.category by "pattern @ $this", but the
     * optional slice 'templateType' only has an EXTENSIBLE binding. The HL7 validator cannot evaluate that
     * discriminator and reports SLICING_CANNOT_BE_EVALUATED, even for correct Consents.
     * Only this exact message is ignored (same filter as in the tests).
     */
    static boolean isKnownSlicingLimitation(SingleValidationMessage m) {
        return "SLICING_CANNOT_BE_EVALUATED".equals(m.getMessageId())
                && m.getMessage() != null
                && (m.getMessage().contains("Consent.category:templateType")
                || m.getMessage().contains("Consent.category:resultType"));
    }

    @Override
    public void discard(String formVersionId) {
        engines.remove(formVersionId);
    }

    private Engine engine(FormVersion version) {
        return engines.computeIfAbsent(version.getId(), id -> {
            try {
                logger.info("Building engine for form version {} ({})", id, version.getTemplateKey());
                return buildEngine(version);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("Cannot build engine for form version " + id + ": " + e.getMessage(), e);
            }
        });
    }

    private Engine buildEngine(FormVersion version) throws Exception {
        IParser parser = fhirContext.newJsonParser();
        FhirResourceLoader loader = new FhirResourceLoader(fhirContext, parser);

        StructureDefinition germanBase = loader.loadStructureDefinitionFromClasspath(GERMAN_PROFILE);
        StructureDefinition miiProfile = loader.loadStructureDefinitionFromString(version.getProfileJson(), "uploaded profile " + version.getProfileSha256());
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentAnswerCodeSystem.json");
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentPolicyCodeSystem.json");
        loader.loadCodeSystemFromClasspath("CodeSystem-MiiConsentVersionModuleCodeSystem.json");
        loader.loadValueSetFromClasspath("ValueSet-MiiConsentPolicyValueSet.json");

        ValidationSupportFactory factory = new ValidationSupportFactory(fhirContext, loader.getPrePopulatedSupport());
        ValidationSupportChain chain = factory.createSupportChain();
        SnapshotGeneratingValidationSupport snapshotSupport = factory.createSnapshotSupport();
        SnapshotGeneratorService snapshots = new SnapshotGeneratorService(chain, snapshotSupport);

        StructureDefinition germanSnapshot = snapshots.generateSnapshot(germanBase, FHIR_BASE_CONSENT);
        loader.getPrePopulatedSupport().addStructureDefinition(germanSnapshot);
        StructureDefinition miiSnapshot = snapshots.generateSnapshot(miiProfile, miiProfile.getBaseDefinition());
        loader.getPrePopulatedSupport().addStructureDefinition(miiSnapshot);

        ExchangeFormatDefinition template = new ConsentTemplateLoader().loadFromString(version.getTemplateJson());
        return new Engine(new ConsentPopulator(template, new FhirConsentConfig(), registryOf(version)), miiSnapshot, new FhirValidatorService(fhirContext, chain));
    }

    /**
     * The validity periods of this form version. A version made before the admin area has none stored and uses the
     * bundled policy-validity-rules.json. Rows without values (a draft that is still being completed) are left out,
     * so a draft can be previewed; activation requires every row to be complete.
     */
    static PolicyPeriodRegistry registryOf(FormVersion version) {
        List<PolicyPeriod> rules = new ArrayList<>();
        for (PolicyValidity v : version.getValidity()) {
            if (v.isComplete()) rules.add(new PolicyPeriod(v.code(), v.display(), v.durationYears(), v.inclusiveEndDay()));
        }
        return rules.isEmpty() ? PolicyPeriodLoader.loadDefault() : PolicyPeriodRegistry.of(rules);
    }

    private static String sha256(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
