package org.example.app.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * One usable consent form: a template together with the profile it is validated against.
 * The uploaded files are stored as they were uploaded, with their SHA-256, so a version never changes.
 * Only the status can change (ACTIVE to RETIRED).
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
