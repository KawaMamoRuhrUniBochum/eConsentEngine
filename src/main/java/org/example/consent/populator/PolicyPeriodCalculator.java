package org.example.consent.populator;

import org.example.consent.model.PolicyPeriod;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

/**
 * Date arithmetic for one policy. Works with calendar days only, so there are no
 * time-of-day or daylight-saving effects. No FHIR classes, so it is easy to test.
 *
 * Start = the consent day. End = start + durationYears; with inclusiveEndDay the end is
 * the day before that anniversary (2026-03-15 + 30 years -> 2056-03-14).
 * A start on 29 February moves to 28 February in a non-leap target year (java.time rule).
 */
public final class PolicyPeriodCalculator {

    /** Start and end as calendar days, both inclusive. */
    public static final class DateRange {
        private final LocalDate start;
        private final LocalDate end;

        DateRange(LocalDate start, LocalDate end) { this.start = start; this.end = end; }

        public LocalDate getStart() { return start; }
        public LocalDate getEnd() { return end; }

        @Override
        public String toString() { return start + " to " + end; }
    }

    private final ZoneId zone;

    public PolicyPeriodCalculator() { this(ZoneId.systemDefault()); }

    /** @param zone the zone that decides which calendar day a consent timestamp falls on */
    public PolicyPeriodCalculator(ZoneId zone) {
        if (zone == null) throw new IllegalArgumentException("zone is required");
        this.zone = zone;
    }

    public DateRange calculate(Date consentDate, PolicyPeriod rule) {
        if (consentDate == null) throw new IllegalArgumentException("consentDate is required");
        return calculate(consentDate.toInstant().atZone(zone).toLocalDate(), rule);
    }

    public DateRange calculate(LocalDate start, PolicyPeriod rule) {
        if (start == null) throw new IllegalArgumentException("start is required");
        if (rule == null || rule.getDurationYears() == null || rule.getInclusiveEndDay() == null) {
            throw new IllegalArgumentException("Incomplete policy rule: " + rule);
        }
        LocalDate end = start.plusYears(rule.getDurationYears());
        if (rule.getInclusiveEndDay()) {
            end = end.minusDays(1);
        }
        return new DateRange(start, end);
    }
}
