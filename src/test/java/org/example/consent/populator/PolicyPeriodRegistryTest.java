package org.example.consent.populator;

import org.example.consent.model.PolicyPeriod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PolicyPeriodRegistry")
class PolicyPeriodRegistryTest {

    private static final String MDAT_ERHEBEN = "2.16.840.1.113883.3.1937.777.24.5.3.6";
    private static final String IDAT_ERHEBEN = "2.16.840.1.113883.3.1937.777.24.5.3.2";

    private static PolicyPeriodRegistry valid() {
        return PolicyPeriodRegistry.of(List.of(
                new PolicyPeriod(IDAT_ERHEBEN, "IDAT erheben", 30, true),
                new PolicyPeriod(MDAT_ERHEBEN, "MDAT erheben", 5, true)));
    }

    private static String problem(java.util.Collection<PolicyPeriod> rules) {
        return assertThrows(IllegalArgumentException.class, () -> PolicyPeriodRegistry.of(rules)).getMessage();
    }

    @Test
    @DisplayName("finds a rule by its code")
    void lookup() {
        PolicyPeriodRegistry r = valid();
        assertEquals(5, r.getByCode(MDAT_ERHEBEN).getDurationYears());
        assertEquals(30, r.getByCode(IDAT_ERHEBEN).getDurationYears());
        assertEquals(2, r.size());
    }

    @Test
    @DisplayName("the display text plays no role: only the code is used")
    void displayIgnored() {
        PolicyPeriodRegistry r = PolicyPeriodRegistry.of(List.of(new PolicyPeriod(MDAT_ERHEBEN, "something else", 5, true)));
        assertTrue(r.find(MDAT_ERHEBEN).isPresent());
        assertTrue(r.find("MDAT erheben").isEmpty());
    }

    @Test
    @DisplayName("codes may carry a urn:oid: prefix and surrounding spaces")
    void normalizesCodes() {
        PolicyPeriodRegistry r = valid();
        assertTrue(r.find("urn:oid:" + MDAT_ERHEBEN).isPresent());
        assertTrue(r.find("  " + MDAT_ERHEBEN + " ").isPresent());
    }

    @Test
    @DisplayName("an unknown code throws a specific exception that names the code")
    void missingCode() {
        MissingPolicyPeriodException e = assertThrows(MissingPolicyPeriodException.class,
                () -> valid().getByCode("9.9.9", "module X"));
        assertEquals("9.9.9", e.getPolicyCode());
        assertTrue(e.getMessage().contains("module X"));
        assertTrue(valid().find("9.9.9").isEmpty());
        assertTrue(valid().find(null).isEmpty());
    }

    @Test
    @DisplayName("a duplicate code rejects the whole file")
    void duplicate() {
        assertTrue(problem(List.of(
                new PolicyPeriod(MDAT_ERHEBEN, "a", 5, true),
                new PolicyPeriod("urn:oid:" + MDAT_ERHEBEN, "b", 30, true))).contains("duplicate code"));
    }

    @Test
    @DisplayName("missing code, missing or non-positive duration, missing inclusiveEndDay are rejected")
    void invalidEntries() {
        PolicyPeriod noCode = new PolicyPeriod(" ", "x", 5, true);
        PolicyPeriod noYears = new PolicyPeriod("1.1", "x", 5, true);
        noYears.setDurationYears(null);
        PolicyPeriod zero = new PolicyPeriod("1.2", "x", 0, true);
        PolicyPeriod negative = new PolicyPeriod("1.3", "x", -5, true);
        PolicyPeriod noFlag = new PolicyPeriod("1.4", "x", 5, true);
        noFlag.setInclusiveEndDay(null);

        assertTrue(problem(List.of(noCode)).contains("code is missing"));
        assertTrue(problem(List.of(noYears)).contains("durationYears is missing"));
        assertTrue(problem(List.of(zero)).contains("must be positive"));
        assertTrue(problem(List.of(negative)).contains("must be positive"));
        assertTrue(problem(List.of(noFlag)).contains("inclusiveEndDay is missing"));
    }

    @Test
    @DisplayName("all problems are listed together")
    void collectsProblems() {
        List<PolicyPeriod> rules = new ArrayList<>();
        rules.add(new PolicyPeriod("1.1", "x", 0, true));
        rules.add(new PolicyPeriod("1.1", "x", 5, true));
        rules.add(null);
        String msg = problem(rules);
        assertTrue(msg.contains("must be positive"));
        assertTrue(msg.contains("duplicate code"));
        assertTrue(msg.contains("is null"));
    }

    @Test
    @DisplayName("an empty or missing list is rejected")
    void empty() {
        assertThrows(IllegalArgumentException.class, () -> PolicyPeriodRegistry.of(List.of()));
        assertThrows(IllegalArgumentException.class, () -> PolicyPeriodRegistry.of(null));
    }
}
