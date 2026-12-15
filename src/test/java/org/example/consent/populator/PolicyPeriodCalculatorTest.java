package org.example.consent.populator;

import org.example.consent.model.PolicyPeriod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PolicyPeriodCalculator")
class PolicyPeriodCalculatorTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private final PolicyPeriodCalculator calc = new PolicyPeriodCalculator(BERLIN);

    private static PolicyPeriod rule(int years, boolean inclusive) {
        return new PolicyPeriod("1.2.3", "x", years, inclusive);
    }

    private static String range(PolicyPeriodCalculator.DateRange r) {
        return r.getStart() + ".." + r.getEnd();
    }

    @Test
    @DisplayName("30 years, inclusive: ends the day before the anniversary")
    void thirtyYears() {
        assertEquals("2026-03-15..2056-03-14", range(calc.calculate(LocalDate.of(2026, 3, 15), rule(30, true))));
    }

    @Test
    @DisplayName("5 years, inclusive")
    void fiveYears() {
        assertEquals("2026-03-15..2031-03-14", range(calc.calculate(LocalDate.of(2026, 3, 15), rule(5, true))));
    }

    @Test
    @DisplayName("not inclusive: ends on the anniversary")
    void notInclusive() {
        assertEquals("2026-03-15..2056-03-15", range(calc.calculate(LocalDate.of(2026, 3, 15), rule(30, false))));
    }

    @Test
    @DisplayName("1 January: the inclusive end is 31 December of the previous year")
    void newYear() {
        assertEquals("2026-01-01..2030-12-31", range(calc.calculate(LocalDate.of(2026, 1, 1), rule(5, true))));
    }

    @Test
    @DisplayName("29 February: the target year has no 29 February, java.time uses 28 February")
    void leapDay() {
        assertEquals("2024-02-29..2054-02-27", range(calc.calculate(LocalDate.of(2024, 2, 29), rule(30, true))));
        assertEquals("2028-02-29..2033-02-27", range(calc.calculate(LocalDate.of(2028, 2, 29), rule(5, true))));
        // 29 February to 29 February (4 years): the real anniversary exists
        assertEquals("2024-02-29..2028-02-28", range(calc.calculate(LocalDate.of(2024, 2, 29), rule(4, true))));
    }

    @Test
    @DisplayName("the end is always after the start, for every day of a leap-year cycle")
    void endAfterStart() {
        LocalDate d = LocalDate.of(2024, 1, 1);
        for (int i = 0; i < 1461; i++, d = d.plusDays(1)) {
            PolicyPeriodCalculator.DateRange r = calc.calculate(d, rule(5, true));
            assertTrue(r.getEnd().isAfter(r.getStart()), "failed for " + d);
            assertEquals(r.getStart().plusYears(5).minusDays(1), r.getEnd());
        }
    }

    @Test
    @DisplayName("the calendar day depends on the zone: 00:30 in Berlin is still the previous day in UTC")
    void zoneDecidesTheDay() {
        Date d = Date.from(LocalDate.of(2026, 3, 15).atTime(0, 30).atZone(BERLIN).toInstant());
        assertEquals(LocalDate.of(2026, 3, 15), calc.calculate(d, rule(5, true)).getStart());
        assertEquals(LocalDate.of(2026, 3, 14),
                new PolicyPeriodCalculator(ZoneId.of("UTC")).calculate(d, rule(5, true)).getStart());
    }

    @Test
    @DisplayName("the five examples of the specification")
    void specificationExamples() {
        Date consent = Date.from(LocalDate.of(2026, 3, 15).atTime(10, 0).atZone(BERLIN).toInstant());
        assertEquals("2026-03-15..2056-03-14", range(calc.calculate(consent, rule(30, true)))); // IDAT erheben
        assertEquals("2026-03-15..2056-03-14", range(calc.calculate(consent, rule(30, true)))); // IDAT speichern, verarbeiten
        assertEquals("2026-03-15..2031-03-14", range(calc.calculate(consent, rule(5, true))));  // MDAT erheben
        assertEquals("2026-03-15..2031-03-14", range(calc.calculate(consent, rule(5, true))));  // KKDAT 5J prospektiv uebertragen
        assertEquals("2026-03-15..2056-03-14", range(calc.calculate(consent, rule(30, true)))); // BIOMAT lagern verarbeiten
    }

    @Test
    @DisplayName("missing input is rejected")
    void invalidInput() {
        assertThrows(IllegalArgumentException.class, () -> calc.calculate((Date) null, rule(5, true)));
        assertThrows(IllegalArgumentException.class, () -> calc.calculate(LocalDate.of(2026, 3, 15), null));
        assertThrows(IllegalArgumentException.class,
                () -> calc.calculate(LocalDate.of(2026, 3, 15), new PolicyPeriod()));
        assertThrows(IllegalArgumentException.class, () -> new PolicyPeriodCalculator(null));
    }
}
