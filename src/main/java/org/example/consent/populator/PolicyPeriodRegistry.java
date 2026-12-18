package org.example.consent.populator;

import org.example.consent.model.PolicyPeriod;

import java.util.*;

/**
 * Validity rules by policy code. Built once, immutable, thread-safe.
 *
 * Loading is strict: a rule file with a duplicate code, a missing field or a non-positive
 * duration is rejected as a whole, with every problem listed. A wrong duration in a
 * consent is worse than a failed start.
 */
public final class PolicyPeriodRegistry {

    private static final String OID_PREFIX = "urn:oid:";

    private final Map<String, PolicyPeriod> byCode;

    private PolicyPeriodRegistry(Map<String, PolicyPeriod> byCode) {
        this.byCode = Collections.unmodifiableMap(byCode);
    }

    public static PolicyPeriodRegistry of(Collection<PolicyPeriod> rules) {
        if (rules == null || rules.isEmpty()) {
            throw new IllegalArgumentException("Policy validity rules are empty");
        }
        List<String> problems = new ArrayList<>();
        Map<String, PolicyPeriod> map = new LinkedHashMap<>();
        int index = 0;
        for (PolicyPeriod r : rules) {
            index++;
            if (r == null) {
                problems.add("entry " + index + " is null");
                continue;
            }
            String code = normalize(r.getCode());
            String where = "entry " + index + (code == null ? "" : " (" + code + ")");
            if (code == null) {
                problems.add(where + ": code is missing");
                continue;
            }
            if (r.getDurationYears() == null) {
                problems.add(where + ": durationYears is missing");
            } else if (r.getDurationYears() <= 0) {
                problems.add(where + ": durationYears must be positive, got " + r.getDurationYears());
            }
            if (r.getInclusiveEndDay() == null) {
                problems.add(where + ": inclusiveEndDay is missing");
            }
            if (map.containsKey(code)) {
                problems.add(where + ": duplicate code");
            } else {
                map.put(code, r);
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid policy validity rules: " + String.join("; ", problems));
        }
        return new PolicyPeriodRegistry(map);
    }

    public Optional<PolicyPeriod> find(String policyCode) {
        String code = normalize(policyCode);
        return code == null ? Optional.empty() : Optional.ofNullable(byCode.get(code));
    }

    /** @throws MissingPolicyPeriodException when there is no rule for the code */
    public PolicyPeriod getByCode(String policyCode) {
        return getByCode(policyCode, null);
    }

    public PolicyPeriod getByCode(String policyCode, String detail) {
        return find(policyCode).orElseThrow(() -> new MissingPolicyPeriodException(policyCode, detail));
    }

    public int size() { return byCode.size(); }

    public Set<String> codes() { return byCode.keySet(); }

    public static String normalize(String code) {
        if (code == null) return null;
        String c = code.trim();
        if (c.regionMatches(true, 0, OID_PREFIX, 0, OID_PREFIX.length())) {
            c = c.substring(OID_PREFIX.length()).trim();
        }
        return c.isEmpty() ? null : c;
    }
}
