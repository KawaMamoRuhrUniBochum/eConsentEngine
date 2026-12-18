package org.example.app.domain;

import java.util.List;

/**
 * How long one policy is valid. A form version carries one of these per policy of its template
 * (frozen when the version is activated). The catalog holds the defaults the admin maintains.
 *
 * durationYears and inclusiveEndDay are null while the admin has not entered them (source MISSING).
 * modules are the module names that use the policy (information for the admin, empty in the catalog).
 */
public record PolicyValidity(String code, String display, Integer durationYears, Boolean inclusiveEndDay,
                             List<String> modules, String source) {

    public static final String CATALOG = "CATALOG";
    public static final String ENTERED = "ENTERED";
    public static final String MISSING = "MISSING";
    public static final int MAX_YEARS = 150;

    public PolicyValidity {
        modules = modules == null ? List.of() : List.copyOf(modules);
    }

    public static PolicyValidity of(String code, String display, int years, boolean inclusive) {
        return new PolicyValidity(code, display, years, inclusive, List.of(), null);
    }

    public boolean isComplete() { return durationYears != null && inclusiveEndDay != null; }

    public PolicyValidity withValues(Integer years, Boolean inclusive, String newDisplay, String newSource) {
        return new PolicyValidity(code, newDisplay != null && !newDisplay.isBlank() ? newDisplay : display,
                years, inclusive, modules, newSource);
    }

    /** Error text when the values cannot be used, otherwise null. */
    public String problem() {
        if (durationYears == null) return "durationYears is missing";
        if (durationYears < 1 || durationYears > MAX_YEARS) return "durationYears must be between 1 and " + MAX_YEARS;
        if (inclusiveEndDay == null) return "inclusiveEndDay is missing";
        return null;
    }
}
