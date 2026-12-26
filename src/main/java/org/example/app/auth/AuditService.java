package org.example.app.auth;

import java.time.Clock;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Writes the audit log. A failure to write is logged loudly but never blocks the request (otherwise a full disk would stop the ward). */
public class AuditService {
    private static final Logger LOG = Logger.getLogger(AuditService.class.getName());
    public static final String SUCCESS = "SUCCESS";
    public static final String DENIED = "DENIED";
    public static final String FAILURE = "FAILURE";

    private final AuditStore store;
    private final Clock clock;

    public AuditService(AuditStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public void log(String actor, String roles, String action, String targetType, String targetId, String outcome, String ip, String detail) {
        try {
            store.append(AuditEntry.of(clock.instant(), actor == null ? "anonymous" : actor, roles == null ? "" : roles, action,
                    targetType, targetId, outcome, ip, detail == null ? null : detail.length() > 500 ? detail.substring(0, 500) : detail));
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "AUDIT LOG COULD NOT BE WRITTEN: " + action + " by " + actor + " (" + outcome + ")", e);
        }
    }

    /** Logs an action of the person whose request is being handled (see CurrentUser). */
    public void logCurrent(String action, String targetType, String targetId, String detail) {
        CurrentUser.Principal u = CurrentUser.get();
        String roles = u == null ? "" : u.roles().stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(","));
        log(u == null ? null : u.username(), roles, action, targetType, targetId, SUCCESS, null, detail);
    }

    public AuditStore store() { return store; }
}
