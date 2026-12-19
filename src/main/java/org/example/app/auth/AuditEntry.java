package org.example.app.auth;

import java.time.Instant;

/**
 * One line of the audit log. actor is the user name ("tablet" for the patient's tablet, "anonymous" when not signed in).
 * action is a fixed name such as consent.view; target says what it concerned (a consent id, a user name ...).
 * outcome is SUCCESS, DENIED (not allowed or not signed in) or FAILURE.
 */
public record AuditEntry(long id, Instant at, String actor, String roles, String action, String targetType, String targetId,
                         String outcome, String ip, String detail) {
    public static AuditEntry of(Instant at, String actor, String roles, String action, String targetType, String targetId,
                                String outcome, String ip, String detail) {
        return new AuditEntry(0, at, actor, roles, action, targetType, targetId, outcome, ip, detail);
    }
}
