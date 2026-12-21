package org.example.consent.submission;

public final class SubmissionProblem {
    public enum Code {
        UNKNOWN_QUESTION,
        ANSWER_FOR_INFO_BLOCK,
        MISSING_ANSWER,
        MANDATORY_DECLINED,
        SIGNATURE_MISSING,
        SIGNER_NAME_MISSING,
        SIGNATURE_FORMAT_MISSING,
        SIGNATURE_IMAGE_INVALID,
        SIGNED_AT_MISSING,
        SIGNED_AT_IN_FUTURE,
        PATIENT_MISSING,
        ORGANIZATION_MISSING,
        SIGNER_FUNCTION_MISSING,
        SIGNED_BEFORE_PATIENT,
        REVOCATION_CHANGES_NOTHING,
        REVOCATION_GRANTS_NEW_CONSENT,
        SECOND_SIGNATURE_MISSING,
        SECOND_SIGNATURE_NOT_EXPECTED,
        SIGNERS_NOT_DIFFERENT
    }

    private final Code code;
    private final String moduleKey;
    private final String message;

    public SubmissionProblem(Code code, String moduleKey, String message) {
        this.code = code;
        this.moduleKey = moduleKey;
        this.message = message;
    }

    public Code getCode() { return code; }
    public String getModuleKey() { return moduleKey; }
    public String getMessage() { return message; }

    @Override
    public String toString() { return code + (moduleKey != null ? " [" + moduleKey + "]" : "") + ": " + message; }
}
