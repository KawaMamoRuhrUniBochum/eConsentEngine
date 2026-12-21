package org.example.app.delivery;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a patient effectively consents to now, per module of a form: the current policy states of gICS (which already take
 * consents and withdrawals into account) mapped back onto the modules of the form through their policies.
 */
public final class EffectiveState {
    private EffectiveState() { }

    public static final String ACCEPTED = "ACCEPTED", WITHDRAWN = "WITHDRAWN", DECLINED = "DECLINED", MIXED = "MIXED", NONE = "NONE";

    public record Module(String name, String state) { }

    /** "domain;name;version" -> "domain;name": policies are compared without version (gICS answers with the version that was signed). */
    static String policyId(String key) {
        if (key == null) return "";
        String[] p = key.split(";", -1);
        return p.length >= 2 ? p[0].trim() + ";" + p[1].trim() : key.trim();
    }

    /** Modules without policies (pure text) are left out. policyStates: policy key (any version) -> gICS status. */
    public static List<Module> modules(Map<String, List<String>> policiesByModule, Map<String, String> policyStates) {
        Map<String, String> states = new TreeMap<>();
        policyStates.forEach((k, v) -> states.put(policyId(k), v));
        List<Module> out = new ArrayList<>();
        new TreeMap<>(policiesByModule).forEach((module, policies) -> {
            if (policies.isEmpty()) return;
            int accepted = 0, withdrawn = 0, declined = 0, missing = 0;
            for (String p : policies) {
                String s = states.get(policyId(p));
                if (s == null) missing++;
                else switch (s) {
                    case "ACCEPTED", "ACCEPTED_OPT_OUT" -> accepted++;
                    case "WITHDRAWN", "INVALIDATED", "EXPIRED" -> withdrawn++;
                    case "DECLINED", "REFUSED", "OBJECTED" -> declined++;
                    default -> missing++;
                }
            }
            int n = policies.size();
            String state = accepted == n ? ACCEPTED : withdrawn == n ? WITHDRAWN : declined == n ? DECLINED : missing == n ? NONE : MIXED;
            String[] k = module.split(";", -1);
            out.add(new Module(k.length >= 2 ? k[1] : module, state));
        });
        return out;
    }
}
