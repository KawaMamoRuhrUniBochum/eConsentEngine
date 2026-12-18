package org.example.app.service;

import org.example.consent.model.*;
import org.example.consent.populator.PolicyPeriodRegistry;

import java.util.*;

/**
 * Finds the policies a template uses: the policy codes (OIDs) of all question modules, in form order.
 * These are exactly the codes the engine will look up when it builds the Consent.
 */
public final class TemplatePolicyScanner {

    /** One policy of a template. label is the policy's own label, modules the names of the modules that use it. */
    public record TemplatePolicy(String code, String label, List<String> modules) { }

    private TemplatePolicyScanner() { }

    public static List<TemplatePolicy> scan(ExchangeFormatDefinition def, String templateKey) {
        Map<String, ConsentTemplate> templates = new HashMap<>();
        for (ConsentTemplate t : nz(def.getTemplatesConsentTemplate())) templates.put(key(t.getDomainName(), t.getName(), t.getVersion()), t);
        Map<String, ConsentModule> modules = new HashMap<>();
        for (ConsentModule m : nz(def.getModulesConsentModule())) modules.put(key(m.getDomainName(), m.getName(), m.getVersion()), m);
        Map<String, ConsentPolicy> policies = new HashMap<>();
        for (ConsentPolicy p : nz(def.getPoliciesConsentPolicy())) policies.put(key(p.getDomainName(), p.getName(), p.getVersion()), p);

        ConsentTemplate template = templates.get(templateKey);
        if (template == null) return List.of();

        List<ModuleAssignment> assignments = new ArrayList<>(nz(template.getModulesAssignedConsentModule()));
        assignments.sort(Comparator.comparingInt(ModuleAssignment::getOrderNumber));

        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, List<String>> usedIn = new LinkedHashMap<>();
        for (ModuleAssignment a : assignments) {
            ConsentModule module = modules.get(a.getModuleKey());
            if (module == null) continue; // the form check reports a missing module
            for (PolicyAssignment pa : nz(module.getPoliciesAssignedConsentPolicy())) {
                ConsentPolicy policy = policies.get(pa.getPolicyKey());
                if (policy == null) continue;
                String code = PolicyPeriodRegistry.normalize(policy.getFhirPolicyCode());
                if (code == null) continue;
                labels.putIfAbsent(code, first(policy.getLabel(), policy.getName()));
                List<String> list = usedIn.computeIfAbsent(code, c -> new ArrayList<>());
                String moduleName = first(module.getLabel(), module.getName());
                if (!list.contains(moduleName)) list.add(moduleName);
            }
        }
        List<TemplatePolicy> result = new ArrayList<>();
        labels.forEach((code, label) -> result.add(new TemplatePolicy(code, label, usedIn.get(code))));
        return result;
    }

    private static String key(String d, String n, String v) {
        return (d == null ? "" : d.trim()) + ";" + (n == null ? "" : n.trim()) + ";" + (v == null ? "" : v.trim());
    }

    private static String first(String a, String b) { return a != null && !a.isBlank() ? a : b; }

    private static <T> List<T> nz(List<T> l) { return l == null ? List.of() : l; }
}
