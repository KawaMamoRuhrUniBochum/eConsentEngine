package org.example.consent.populator;

/** A policy code in the template has no entry in policy-validity-rules.json. */
public class MissingPolicyPeriodException extends IllegalStateException {

    private final String policyCode;

    public MissingPolicyPeriodException(String policyCode, String detail) {
        super("No validity rule for policy code " + policyCode + (detail == null ? "" : " (" + detail + ")")
                + ". Enter its validity period in the admin area (policy validity).");
        this.policyCode = policyCode;
    }

    public String getPolicyCode() { return policyCode; }
}
