package org.example.consent.model;

/**
 * One entry of policy-validity-rules.json: how long a single policy is valid.
 * The policy is identified by its FHIR policy code (OID), never by its display text.
 */
public class PolicyPeriod {

    private String code;
    private String display;
    private Integer durationYears;
    private Boolean inclusiveEndDay;

    public PolicyPeriod() { }

    public PolicyPeriod(String code, String display, int durationYears, boolean inclusiveEndDay) {
        this.code = code;
        this.display = display;
        this.durationYears = durationYears;
        this.inclusiveEndDay = inclusiveEndDay;
    }

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }

    public String getDisplay() { return display; }
    public void setDisplay(String display) { this.display = display; }

    public Integer getDurationYears() { return durationYears; }
    public void setDurationYears(Integer durationYears) { this.durationYears = durationYears; }

    /** true: the period ends on the day before the anniversary (start 2026-03-15, 30 years -> 2056-03-14). */
    public Boolean getInclusiveEndDay() { return inclusiveEndDay; }
    public void setInclusiveEndDay(Boolean inclusiveEndDay) { this.inclusiveEndDay = inclusiveEndDay; }

    @Override
    public String toString() {
        return "PolicyPeriod{code='" + code + "', durationYears=" + durationYears
                + ", inclusiveEndDay=" + inclusiveEndDay + '}';
    }
}
