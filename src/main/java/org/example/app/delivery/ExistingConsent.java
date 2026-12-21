package org.example.app.delivery;

import java.util.Map;

/**
 * What the target already holds for a patient and a consent template (advice for staff before a new consent is started).
 * state: NONE (nothing there), VALID, INVALID (e.g. withdrawn completely or marked faulty in gICS).
 */
public record ExistingConsent(String state, String templateKey, String signedAt, String qualityType, Map<String, String> moduleStates) {
    public static final String NONE = "NONE", VALID = "VALID", INVALID = "INVALID";

    public ExistingConsent {
        moduleStates = moduleStates == null ? Map.of() : Map.copyOf(moduleStates);
    }

    public static ExistingConsent none() { return new ExistingConsent(NONE, null, null, null, Map.of()); }

    public long count(String status) { return moduleStates.values().stream().filter(status::equals).count(); }
}
