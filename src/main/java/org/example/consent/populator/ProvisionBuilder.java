package org.example.consent.populator;

import org.example.consent.model.*;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Period;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Builds the provisions (structured consent decisions) for the Consent resource.
 *
 * Structure:
 *  - one main provision, with the template-level period (unchanged);
 *  - one nested provision for every individual policy, each with exactly one policy code
 *    and its own period taken from policy-validity-rules.json (looked up by policy code);
 *  - the permit/deny decision of the parent module is copied to every policy of that module.
 */
public class ProvisionBuilder {

    private static final Logger logger = LoggerFactory.getLogger(ProvisionBuilder.class);

    private final ModuleResolver moduleResolver;
    private final PeriodCalculator periodCalculator;
    private final PolicyPeriodRegistry policyPeriods;

    public ProvisionBuilder(ModuleResolver moduleResolver, PeriodCalculator periodCalculator,
                            PolicyPeriodRegistry policyPeriods) {
        if (policyPeriods == null) {
            throw new IllegalArgumentException("Policy validity rules are required");
        }
        this.moduleResolver = moduleResolver;
        this.periodCalculator = periodCalculator;
        this.policyPeriods = policyPeriods;
    }

    /**
     * Build all provisions (main + one nested provision per policy) from template and decisions
     *
     * @throws MissingPolicyPeriodException if a policy code has no validity rule
     * @throws IllegalStateException if the same policy code appears twice in one template
     */
    public Consent.ProvisionComponent buildProvisions(ConsentTemplate consentTemplate,
                                                      ConsentRequest request,
                                                      TemplateConfiguration config,
                                                      Date consentDate) {
        Date startDate = consentDate != null ? consentDate : new Date();
        logger.info("Building provisions with start date: {}", startDate);

        Consent.ProvisionComponent mainProvision = new Consent.ProvisionComponent();

        String provisionType = getMainProvisionType(request);
        Consent.ConsentProvisionType type = "permit".equalsIgnoreCase(provisionType) ?
                Consent.ConsentProvisionType.PERMIT : Consent.ConsentProvisionType.DENY;
        mainProvision.setType(type);
        logger.info("Main provision type: {}", type);

        // The main provision keeps the template-level period.
        Period mainPeriod = periodCalculator.createPeriod(startDate, config.validityPeriod);
        mainProvision.setPeriod(mainPeriod);
        logger.info("Main provision period: {} to {}", mainPeriod.getStart(), mainPeriod.getEnd());

        if (consentTemplate.getModulesAssignedConsentModule() != null) {
            List<ModuleAssignment> sortedModules = new ArrayList<>(consentTemplate.getModulesAssignedConsentModule());
            sortedModules.sort(Comparator.comparingInt(ModuleAssignment::getOrderNumber));

            Map<String, ModuleDecision> decisionMap = buildDecisionMap(request);
            Set<String> seenPolicyCodes = new HashSet<>();
            int count = 0;

            for (ModuleAssignment assignment : sortedModules) {
                ConsentModule module = moduleResolver.getModule(assignment.getModuleKey());
                if (ModuleTypeDetector.isIntroModule(module)) {
                    continue;
                }
                ModuleDecision decision = decisionMap.get(assignment.getModuleKey());
                Consent.ConsentProvisionType moduleType = decisionToType(decision);

                for (Consent.ProvisionComponent policyProvision :
                        buildPolicyProvisions(module, moduleType, startDate, config, seenPolicyCodes)) {
                    mainProvision.addProvision(policyProvision);
                    count++;
                }
            }

            logger.info("Built {} policy provisions", count);
        }

        return mainProvision;
    }

    /** One provision per policy of the module. Each has one code and its own period. */
    private List<Consent.ProvisionComponent> buildPolicyProvisions(ConsentModule module,
                                                                   Consent.ConsentProvisionType type,
                                                                   Date startDate,
                                                                   TemplateConfiguration config,
                                                                   Set<String> seenPolicyCodes) {
        List<Consent.ProvisionComponent> result = new ArrayList<>();

        String policySystem = config.policyValueSet;
        if (policySystem == null) {
            policySystem = "urn:oid:2.16.840.1.113883.3.1937.777.24.5.3";
        }

        List<PolicyAssignment> policyAssignments = module.getPoliciesAssignedConsentPolicy();
        if (policyAssignments == null) {
            return result;
        }

        for (PolicyAssignment policyAssignment : policyAssignments) {
            String policyKey = policyAssignment.getPolicyKey();
            ConsentPolicy policy = moduleResolver.getPolicy(policyKey);
            if (policy == null) {
                logger.warn("Policy not found: {}", policyKey);
                continue;
            }
            String fhirCode = policy.getFhirPolicyCode();
            if (fhirCode == null || fhirCode.isEmpty()) {
                logger.warn("Policy {} has no FHIR code - skipped", policyKey);
                continue;
            }

            // The same code twice could produce a permit and a deny for one policy.
            if (!seenPolicyCodes.add(PolicyPeriodRegistry.normalize(fhirCode))) {
                throw new IllegalStateException("Policy code " + fhirCode + " appears more than once in the template"
                        + " (module " + module.getName() + ", policy " + policyKey + ")");
            }

            PolicyPeriod rule = policyPeriods.getByCode(fhirCode,
                    "policy " + policyKey + ", module " + module.getName());

            Consent.ProvisionComponent provision = new Consent.ProvisionComponent();
            provision.setType(type);
            provision.setPeriod(periodCalculator.createPolicyPeriod(startDate, rule));

            CodeableConcept code = new CodeableConcept();
            code.addCoding()
                    .setSystem(policySystem)
                    .setCode(fhirCode)
                    .setDisplay(policy.getLabel());
            provision.addCode(code);

            logger.debug("Policy provision {} ({}): {} {} to {}", fhirCode, policy.getLabel(), type,
                    provision.getPeriod().getStartElement().getValueAsString(),
                    provision.getPeriod().getEndElement().getValueAsString());
            result.add(provision);
        }

        if (result.isEmpty()) {
            logger.warn("Module {} has no usable policy codes - no provisions created", module.getName());
        }
        return result;
    }

    /** ACCEPTED -> permit, DECLINED or no decision -> deny. */
    private Consent.ConsentProvisionType decisionToType(ModuleDecision decision) {
        String provisionType = "deny";
        if (decision != null) {
            if ("ACCEPTED".equalsIgnoreCase(decision.getStatus())) {
                provisionType = "permit";
            } else if ("DECLINED".equalsIgnoreCase(decision.getStatus())) {
                provisionType = "deny";
            } else if (decision.getProvisionType() != null) {
                provisionType = decision.getProvisionType();
            }
        }
        return "permit".equalsIgnoreCase(provisionType) ?
                Consent.ConsentProvisionType.PERMIT : Consent.ConsentProvisionType.DENY;
    }

    private Map<String, ModuleDecision> buildDecisionMap(ConsentRequest request) {
        Map<String, ModuleDecision> decisionMap = new HashMap<>();
        if (request.getModuleDecisions() != null) {
            for (ModuleDecision decision : request.getModuleDecisions()) {
                decisionMap.put(decision.getModuleKey(), decision);
            }
        }
        return decisionMap;
    }

    private String getMainProvisionType(ConsentRequest request) {
        return request.getMainProvisionType() != null ? request.getMainProvisionType() : "deny";
    }
}
