package org.example.app.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/**
 * One usable consent form: a template together with the profile it is validated against and the validity
 * periods of its policies. The uploaded files are stored as they were uploaded, with their SHA-256.
 * Files and validity of an ACTIVE version never change (a change is a new version). While the version is a
 * DRAFT the admin completes the validity table. The status can change (DRAFT to ACTIVE, ACTIVE to RETIRED and back).
 */
public final class FormVersion {
    private final String id;
    private final String templateKey;
    private final String templateJson;
    private final String profileJson;
    private final String templateSha256;
    private final String profileSha256;
    private final Instant createdAt;
    private volatile FormVersionStatus status;
    private volatile List<PolicyValidity> validity = List.of();
    private volatile Instant activatedAt;
    private volatile String createdFrom;
    private volatile Integer minAgeYears;
    private volatile Integer maxAgeYears;
    private volatile SignerRole signerRole = SignerRole.PATIENT;
    private volatile PlaceholderConfirmation placeholderConfirmation;

    public FormVersion(String id, String templateKey, String templateJson, String profileJson,
                       FormVersionStatus status, Instant createdAt) {
        this.id = require(id, "id");
        this.templateKey = require(templateKey, "templateKey");
        this.templateJson = require(templateJson, "templateJson");
        this.profileJson = require(profileJson, "profileJson");
        this.templateSha256 = sha256(templateJson);
        this.profileSha256 = sha256(profileJson);
        this.status = status != null ? status : FormVersionStatus.ACTIVE;
        this.createdAt = createdAt;
        if (this.status == FormVersionStatus.ACTIVE) this.activatedAt = createdAt;
    }

    /** Rebuilds a version read from the database, with everything that was changed after it was created. */
    public static FormVersion restore(String id, String templateKey, String templateJson, String profileJson, FormVersionStatus status,
                                      Instant createdAt, Instant activatedAt, String createdFrom, List<PolicyValidity> validity) {
        FormVersion v = new FormVersion(id, templateKey, templateJson, profileJson, status, createdAt);
        v.setActivatedAt(activatedAt);
        v.setCreatedFrom(createdFrom);
        v.setValidity(validity);
        return v;
    }

    public String getId() { return id; }
    public String getTemplateKey() { return templateKey; }
    public String getTemplateJson() { return templateJson; }
    public String getProfileJson() { return profileJson; }
    public String getTemplateSha256() { return templateSha256; }
    public String getProfileSha256() { return profileSha256; }
    public Instant getCreatedAt() { return createdAt; }
    public FormVersionStatus getStatus() { return status; }
    public void setStatus(FormVersionStatus status) { this.status = status; }
    public boolean isActive() { return status == FormVersionStatus.ACTIVE; }
    public boolean isDraft() { return status == FormVersionStatus.DRAFT; }

    /** Validity per policy of the template. Empty for versions made before the admin area existed (engine default rules apply). */
    public List<PolicyValidity> getValidity() { return validity; }
    public void setValidity(List<PolicyValidity> validity) { this.validity = validity == null ? List.of() : List.copyOf(validity); }

    public Instant getActivatedAt() { return activatedAt; }
    public void setActivatedAt(Instant activatedAt) { this.activatedAt = activatedAt; }

    /** Id of the version this one was copied from, or null. */
    public String getCreatedFrom() { return createdFrom; }
    public void setCreatedFrom(String createdFrom) { this.createdFrom = createdFrom; }

    /** First age (in whole years, inclusive) this form is meant for, or null: no lower limit. Advice for staff, never a block. */
    public Integer getMinAgeYears() { return minAgeYears; }
    /** Last age (in whole years, inclusive) this form is meant for, or null: no upper limit. */
    public Integer getMaxAgeYears() { return maxAgeYears; }

    /** Who signs this form (default PATIENT). */
    public SignerRole getSignerRole() { return signerRole; }
    public void setSignerRole(SignerRole role) { this.signerRole = role == null ? SignerRole.PATIENT : role; }
    public boolean isGuardianForm() { return signerRole == SignerRole.GUARDIAN; }

    /** Set when the version was activated although the template still had placeholders (reason, who, when); otherwise null. */
    public PlaceholderConfirmation getPlaceholderConfirmation() { return placeholderConfirmation; }
    public void setPlaceholderConfirmation(PlaceholderConfirmation c) { this.placeholderConfirmation = c; }

    public void setAgeRange(Integer min, Integer max) {
        checkAgeRange(min, max);
        this.minAgeYears = min;
        this.maxAgeYears = max;
    }

    public static void checkAgeRange(Integer min, Integer max) {
        if (min != null && (min < 0 || min > 120)) throw new IllegalArgumentException("minAgeYears must be between 0 and 120");
        if (max != null && (max < 0 || max > 120)) throw new IllegalArgumentException("maxAgeYears must be between 0 and 120");
        if (min != null && max != null && min > max) throw new IllegalArgumentException("minAgeYears must not be greater than maxAgeYears");
    }

    /** true when the age is inside the range (a missing limit is no limit). */
    public boolean fitsAge(int ageYears) {
        return (minAgeYears == null || ageYears >= minAgeYears) && (maxAgeYears == null || ageYears <= maxAgeYears);
    }

    public List<PolicyValidity> missingValidity() {
        return validity.stream().filter(v -> !v.isComplete()).toList();
    }

    private static String require(String v, String name) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException(name + " is required");
        return v;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
