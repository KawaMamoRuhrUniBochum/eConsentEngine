package org.example.app.auth;

import java.time.Instant;
import java.util.List;

/** Append only: there is no update and no delete. */
public interface AuditStore {
    /** Filter values may be null. actor and action match exactly, except that action may end with * (prefix). */
    record Query(Instant from, Instant to, String actor, String action, String outcome, int limit, int offset) { }

    void append(AuditEntry entry);
    /** Newest first. */
    List<AuditEntry> find(Query query);
    long count(Query query);
}
