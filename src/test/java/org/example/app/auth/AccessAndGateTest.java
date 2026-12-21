package org.example.app.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AccessAndGateTest {
    final AuthServiceTest.TestClock clock = new AuthServiceTest.TestClock();
    final InMemoryUserStore users = new InMemoryUserStore();
    final InMemoryAuditStore auditStore = new InMemoryAuditStore();
    final AuditService audit = new AuditService(auditStore, clock);
    final AuthSettings settings = new AuthSettings("local", 5, Duration.ofMinutes(15), Duration.ofMinutes(30), Duration.ofHours(12), false, null, 1000);
    final AuthService auth = new AuthService(users, new InMemoryAuthSessionStore(), audit, new PasswordHasher(1000), settings, clock);
    final RequestGate gate = new RequestGate(settings, auth, new AccessRules(), audit);
    final AccessRules rules = new AccessRules();

    static final String PW = "correct horse battery";

    AuthService.Login loginAs(String name, Role... roles) {
        auth.createUser("t", name, name, EnumSet.copyOf(java.util.List.of(roles)), PW, false, null);
        return auth.login(name, PW, null);
    }

    boolean ok(RequestGate.Result r) { return r.allowed(); }

    // ------------------------------------------------------------------ rules

    @Test void publicEndpointsAreOnlyLoginAndTablet() {
        assertTrue(rules.decide("POST", "/auth/login").isPublic());
        assertTrue(rules.decide("GET", "/sessions/abc/form").isPublic());
        assertTrue(rules.decide("POST", "/sessions/abc/submission").isPublic());
        assertFalse(rules.decide("GET", "/sessions").isPublic());
        assertFalse(rules.decide("POST", "/sessions").isPublic());
        assertFalse(rules.decide("GET", "/consents").isPublic());
        assertFalse(rules.decide("GET", "/admin/audit").isPublic());
    }

    @Test void unknownPathsAndMethodsAreDenied() {
        assertEquals(AccessRules.Kind.DENY, rules.decide("GET", "/nope").kind());
        assertEquals(AccessRules.Kind.DENY, rules.decide("DELETE", "/consents/1").kind());
        assertEquals(AccessRules.Kind.DENY, rules.decide("PUT", "/sessions").kind());
        assertEquals(AccessRules.Kind.DENY, rules.decide("GET", "/sessions/abc/submission").kind());
        assertEquals(AccessRules.Kind.DENY, rules.decide("GET", "/actuator/env").kind());
        assertEquals(AccessRules.Kind.DENY, rules.decide("GET", "/").kind());
    }

    @Test void trailingSlashAndQueryAreIgnored() {
        assertEquals("consent.list", rules.decide("GET", "/consents/").action());
        assertEquals("audit.view", rules.decide("GET", "/admin/audit?actor=x").action());
    }

    @Test void everyRoleHasOnlyItsRights() {
        // the matrix of the README
        String[][] cases = {
                // method, path, ADMIN, STAFF, DOCTOR, AUDITOR
                {"POST", "/sessions", "n", "y", "n", "n"},
                {"GET", "/sessions", "n", "y", "y", "n"},
                {"POST", "/sessions/1/cancel", "n", "y", "n", "n"},
                {"GET", "/consents", "n", "y", "y", "y"},
                {"GET", "/consents/1/pdf", "n", "y", "y", "y"},
                {"POST", "/consents/1/countersignature", "n", "n", "y", "n"},
                {"POST", "/documents/verify", "n", "y", "y", "y"},
                {"GET", "/admin/audit", "y", "n", "n", "y"},
                {"GET", "/admin/users", "y", "n", "n", "n"},
                {"POST", "/admin/users", "y", "n", "n", "n"},
                {"POST", "/admin/form-drafts", "y", "n", "n", "n"},
                {"POST", "/admin/form-versions/1/activate", "y", "n", "n", "n"},
                {"PUT", "/admin/policy-validity", "y", "n", "n", "n"},
                {"GET", "/admin/delivery", "y", "n", "n", "n"},
                {"GET", "/admin/gics-withdrawal-templates", "y", "n", "n", "n"},
                {"PUT", "/admin/gics-withdrawal-templates/PARTIAL", "y", "n", "n", "n"},
                {"DELETE", "/admin/gics-withdrawal-templates/FULL", "y", "n", "n", "n"},
                {"POST", "/admin/delivery/1/retry", "y", "n", "n", "n"},
                {"GET", "/swagger-ui/index.html", "y", "n", "n", "n"},
                {"GET", "/v3/api-docs", "y", "n", "n", "n"},
                {"GET", "/form-versions", "y", "y", "y", "n"},
                {"PUT", "/admin/form-versions/1/age-range", "y", "n", "n", "n"},
                {"PUT", "/admin/form-versions/1/signer-role", "y", "n", "n", "n"},
                {"POST", "/patients/search", "n", "y", "n", "n"},
                {"POST", "/patients/consent-status", "n", "y", "n", "n"},
                {"POST", "/consents/1/revocation", "n", "y", "n", "n"},
                {"GET", "/patients/config", "n", "y", "n", "n"},
        };
        Role[] order = {Role.ADMIN, Role.STAFF, Role.DOCTOR, Role.AUDITOR};
        for (String[] c : cases) {
            AccessRules.Decision d = rules.decide(c[0], c[1]);
            for (int i = 0; i < 4; i++) {
                boolean allowed = d.kind() == AccessRules.Kind.ROLES && d.roles().contains(order[i]);
                assertEquals(c[2 + i].equals("y"), allowed, c[0] + " " + c[1] + " for " + order[i]);
            }
        }
    }

    @Test void auditorIsReadOnly() {
        for (String[] c : new String[][]{{"POST", "/sessions"}, {"POST", "/consents/1/countersignature"}, {"POST", "/admin/form-drafts"},
                {"PUT", "/admin/users/1"}, {"POST", "/admin/delivery/test"}}) {
            assertFalse(rules.decide(c[0], c[1]).roles().contains(Role.AUDITOR), c[0] + " " + c[1]);
        }
    }

    @Test void idOfFindsTheTarget() {
        assertEquals("c1", AccessRules.idOf("/consents/c1/pdf"));
        assertEquals("s1", AccessRules.idOf("/sessions/s1/cancel"));
        assertEquals("u1", AccessRules.idOf("/admin/users/u1/unlock"));
        assertNull(AccessRules.idOf("/consents"));
        assertNull(AccessRules.idOf("/admin/delivery/test"));
    }

    // ------------------------------------------------------------------ gate

    @Test void withoutLoginProtectedEndpointsGive401AndAreLogged() {
        RequestGate.Result r = gate.check("GET", "/consents", null, null, "9.9.9.9");
        assertEquals(401, r.status());
        assertEquals(1L, auditStore.count(new AuditStore.Query(null, null, "anonymous", "consent.list", "DENIED", 10, 0)));
    }

    @Test void meWithoutLoginIs401ButNotLogged() {
        assertEquals(401, gate.check("GET", "/auth/me", null, null, null).status());
        assertEquals(0L, auditStore.count(new AuditStore.Query(null, null, null, null, null, 10, 0)));
    }

    @Test void tabletEndpointsNeedNoLoginAndAreLoggedAsTablet() {
        RequestGate.Result r = gate.check("POST", "/sessions/s1/submission", null, null, "5.5.5.5");
        assertTrue(r.allowed());
        gate.completed(r, "POST", "/sessions/s1/submission", 201, "5.5.5.5");
        AuditEntry e = auditStore.find(new AuditStore.Query(null, null, null, "tablet.submit", null, 10, 0)).get(0);
        assertEquals("tablet", e.actor());
        assertEquals("s1", e.targetId());
        assertEquals("SUCCESS", e.outcome());
    }

    @Test void failedRequestIsLoggedAsFailure() {
        AuthService.Login l = loginAs("doc", Role.DOCTOR);
        RequestGate.Result r = gate.check("GET", "/consents/c1", l.token(), null, null);
        assertTrue(r.allowed());
        gate.completed(r, "GET", "/consents/c1", 404, null);
        AuditEntry e = auditStore.find(new AuditStore.Query(null, null, "doc", "consent.view", null, 10, 0)).get(0);
        assertEquals("FAILURE", e.outcome());
        assertEquals("c1", e.targetId());
        assertEquals("DOCTOR", e.roles());
    }

    @Test void readsOfConsentsAreLogged() {
        AuthService.Login l = loginAs("aud", Role.AUDITOR);
        RequestGate.Result r = gate.check("GET", "/consents/c7/pdf", l.token(), null, "1.2.3.4");
        gate.completed(r, "GET", "/consents/c7/pdf", 200, "1.2.3.4");
        AuditEntry e = auditStore.find(new AuditStore.Query(null, null, "aud", "consent.pdf.download", "SUCCESS", 10, 0)).get(0);
        assertEquals("c7", e.targetId());
        assertEquals("1.2.3.4", e.ip());
    }

    @Test void wrongRoleGives403AndIsLogged() {
        AuthService.Login l = loginAs("aud", Role.AUDITOR);
        RequestGate.Result r = gate.check("POST", "/sessions", l.token(), l.principal().csrfToken(), null);
        assertEquals(403, r.status());
        assertEquals("FORBIDDEN", r.code());
        assertEquals(1L, auditStore.count(new AuditStore.Query(null, null, "aud", "session.start", "DENIED", 10, 0)));
    }

    @Test void stateChangingCallsNeedTheCsrfToken() {
        AuthService.Login l = loginAs("staff1", Role.STAFF);
        assertEquals("CSRF", gate.check("POST", "/sessions", l.token(), null, null).code());
        assertEquals("CSRF", gate.check("POST", "/sessions", l.token(), "wrong", null).code());
        assertTrue(gate.check("POST", "/sessions", l.token(), l.principal().csrfToken(), null).allowed());
        assertTrue(gate.check("GET", "/sessions", l.token(), null, null).allowed(), "reads need no token");
    }

    @Test void unknownPathIs404ForSignedInUsers() {
        AuthService.Login l = loginAs("admin1", Role.ADMIN);
        assertEquals(404, gate.check("GET", "/actuator/env", l.token(), null, null).status());
    }

    @Test void mustChangePasswordBlocksEverythingExceptAuthEndpoints() {
        auth.createUser("t", "newbie", "New", Set.of(Role.ADMIN, Role.STAFF), PW, true, null);
        AuthService.Login l = auth.login("newbie", PW, null);
        RequestGate.Result r = gate.check("GET", "/consents", l.token(), null, null);
        assertEquals(403, r.status());
        assertEquals("PASSWORD_CHANGE_REQUIRED", r.code());
        assertTrue(gate.check("GET", "/auth/me", l.token(), null, null).allowed());
        assertTrue(gate.check("POST", "/auth/password", l.token(), l.principal().csrfToken(), null).allowed());
        assertTrue(gate.check("POST", "/auth/logout", l.token(), l.principal().csrfToken(), null).allowed());
    }

    @Test void userWithSeveralRolesGetsTheUnion() {
        AuthService.Login l = loginAs("multi", Role.STAFF, Role.DOCTOR);
        assertTrue(gate.check("POST", "/sessions", l.token(), l.principal().csrfToken(), null).allowed());
        assertTrue(gate.check("POST", "/consents/1/countersignature", l.token(), l.principal().csrfToken(), null).allowed());
        assertEquals(403, gate.check("GET", "/admin/audit", l.token(), null, null).status());
    }

    @Test void authOffTreatsEveryoneAsAdminButStillKnowsUnknownPaths() {
        AuthSettings off = new AuthSettings("off", 5, Duration.ofMinutes(15), Duration.ofMinutes(30), Duration.ofHours(12), false, null, 1000);
        RequestGate g = new RequestGate(off, auth, rules, audit);
        RequestGate.Result r = g.check("POST", "/admin/form-drafts", null, null, null);
        assertTrue(r.allowed());
        assertEquals(4, r.principal().roles().size());
        assertEquals(404, g.check("GET", "/nope", null, null, null).status());
    }

    @Test void sessionOfDisabledUserStopsWorkingAtOnce() {
        AuthService.Login a = loginAs("boss", Role.ADMIN);
        AuthService.Login b = loginAs("other", Role.ADMIN);
        String otherId = users.findByUsername("other").get().id();
        auth.updateUser("boss", users.findByUsername("boss").get().id(), otherId, "other", Set.of(Role.ADMIN), false, null);
        assertEquals(401, gate.check("GET", "/admin/users", b.token(), null, null).status());
        assertTrue(gate.check("GET", "/admin/users", a.token(), null, null).allowed());
    }

    // ------------------------------------------------------------------ stores

    @Test void auditStoreFiltersAndPagesNewestFirst() {
        for (int i = 0; i < 5; i++) audit.log("u" + (i % 2), "STAFF", i < 3 ? "consent.view" : "session.start", "x", "id" + i, "SUCCESS", null, null);
        audit.log("u0", "STAFF", "consent.pdf.download", "x", "idx", "DENIED", null, null);
        var all = auditStore.find(new AuditStore.Query(null, null, null, null, null, 100, 0));
        assertEquals(6, all.size());
        assertEquals("idx", all.get(0).targetId());
        assertTrue(all.get(0).id() > all.get(1).id());
        assertEquals(4L, auditStore.count(new AuditStore.Query(null, null, null, "consent.*", null, 100, 0)));
        assertEquals(1L, auditStore.count(new AuditStore.Query(null, null, null, null, "DENIED", 100, 0)));
        assertEquals(3L, auditStore.count(new AuditStore.Query(null, null, "U0", null, "SUCCESS", 100, 0)));
        assertEquals(2, auditStore.find(new AuditStore.Query(null, null, null, null, null, 2, 1)).size());
        assertEquals(0L, auditStore.count(new AuditStore.Query(clock.now.plusSeconds(5), null, null, null, null, 10, 0)));
    }

    @Test void auditLogHasNoWayToChangeOrDelete() {
        for (var m : AuditStore.class.getMethods()) {
            String n = m.getName();
            assertTrue(n.equals("append") || n.equals("find") || n.equals("count"), "unexpected method " + n);
        }
    }

    @Test void auditFailureNeverBreaksTheRequest() {
        AuditStore broken = new AuditStore() {
            public void append(AuditEntry e) { throw new IllegalStateException("disk full"); }
            public java.util.List<AuditEntry> find(Query q) { return java.util.List.of(); }
            public long count(Query q) { return 0; }
        };
        assertDoesNotThrow(() -> new AuditService(broken, clock).log("a", "", "x", "t", "i", "SUCCESS", null, null));
    }

    @Test void likePatternEscapesWildcards() {
        assertEquals("consent.%", JdbcAuditStore.likeOf("consent.*"));
        assertEquals("consent\\_pdf", JdbcAuditStore.likeOf("consent_pdf"));
        assertEquals("100\\%", JdbcAuditStore.likeOf("100%"));
        assertNull(JdbcAuditStore.likeOf(null));
    }
}
