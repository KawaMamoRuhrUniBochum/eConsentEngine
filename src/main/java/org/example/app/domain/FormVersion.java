package org.example.app.domain;

import java.time.Instant;

/**
 * One usable consent form: a template together with the profile it is validated against.
 * Immutable except for the status. Step 3 (upload and check) will store the uploaded files themselves;
 * for now they are named classpath resources.
 */
public final class FormVersion {

    private final String id;
    private final String templateKey;
    private final String templateResource;
    private final String profileResource;
    private final Instant createdAt;
    private volatile FormVersionStatus status;

    public FormVersion(String id, String templateKey, String templateResource, String profileResource,
                       FormVersionStatus status, Instant createdAt) {
        this.id = require(id, "id");
        this.templateKey = require(templateKey, "templateKey");
        this.templateResource = require(templateResource, "templateResource");
        this.profileResource = require(profileResource, "profileResource");
        this.status = status != null ? status : FormVersionStatus.ACTIVE;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getTemplateKey() { return templateKey; }
    public String getTemplateResource() { return templateResource; }
    public String getProfileResource() { return profileResource; }
    public Instant getCreatedAt() { return createdAt; }
    public FormVersionStatus getStatus() { return status; }
    public void setStatus(FormVersionStatus status) { this.status = status; }
    public boolean isActive() { return status == FormVersionStatus.ACTIVE; }

    private static String require(String v, String name) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException(name + " is required");
        return v;
    }
}
