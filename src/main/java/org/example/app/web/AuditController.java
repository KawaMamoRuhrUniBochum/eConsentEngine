package org.example.app.web;

import org.example.app.auth.AuditService;
import org.example.app.auth.AuditStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** Read the audit log (ADMIN and AUDITOR). There is deliberately no way to change or delete an entry. */
@RestController
@RequestMapping("/admin/audit")
public class AuditController {
    private final AuditStore store;

    public AuditController(AuditService audit) { this.store = audit.store(); }

    @GetMapping
    public AuthDtos.AuditPageDto list(@RequestParam(name = "from", required = false) String from,
                                      @RequestParam(name = "to", required = false) String to,
                                      @RequestParam(name = "actor", required = false) String actor,
                                      @RequestParam(name = "action", required = false) String action,
                                      @RequestParam(name = "outcome", required = false) String outcome,
                                      @RequestParam(name = "limit", defaultValue = "100") int limit,
                                      @RequestParam(name = "offset", defaultValue = "0") int offset) {
        int lim = Math.max(1, Math.min(limit, 500));
        int off = Math.max(0, offset);
        AuditStore.Query q = new AuditStore.Query(instant(from, "from"), instant(to, "to"), actor, action, outcome, lim, off);
        return new AuthDtos.AuditPageDto(store.count(q), lim, off, store.find(q));
    }

    private static Instant instant(String s, String name) {
        if (s == null || s.isBlank()) return null;
        try { return Instant.parse(s.trim()); }
        catch (java.time.format.DateTimeParseException e) { throw new IllegalArgumentException(name + " must be an ISO time such as 2026-12-19T08:00:00Z"); }
    }
}
