package org.example.app.auth;

import java.util.ArrayList;
import java.util.List;

public class InMemoryAuditStore implements AuditStore {
    private final List<AuditEntry> entries = new ArrayList<>();
    private long next = 1;

    @Override
    public synchronized void append(AuditEntry e) {
        entries.add(new AuditEntry(next++, e.at(), e.actor(), e.roles(), e.action(), e.targetType(), e.targetId(), e.outcome(), e.ip(), e.detail()));
    }

    @Override
    public synchronized List<AuditEntry> find(Query q) {
        List<AuditEntry> out = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) if (matches(entries.get(i), q)) out.add(entries.get(i));
        int from = Math.min(Math.max(0, q.offset()), out.size());
        int to = Math.min(out.size(), from + Math.max(1, q.limit()));
        return new ArrayList<>(out.subList(from, to));
    }

    @Override
    public synchronized long count(Query q) { return entries.stream().filter(e -> matches(e, q)).count(); }

    static boolean matches(AuditEntry e, Query q) {
        if (q.from() != null && e.at().isBefore(q.from())) return false;
        if (q.to() != null && e.at().isAfter(q.to())) return false;
        if (q.actor() != null && !q.actor().isBlank() && !q.actor().equalsIgnoreCase(e.actor())) return false;
        if (q.outcome() != null && !q.outcome().isBlank() && !q.outcome().equalsIgnoreCase(e.outcome())) return false;
        String a = q.action();
        if (a != null && !a.isBlank()) {
            if (a.endsWith("*")) { if (!e.action().startsWith(a.substring(0, a.length() - 1))) return false; }
            else if (!a.equals(e.action())) return false;
        }
        return true;
    }
}
