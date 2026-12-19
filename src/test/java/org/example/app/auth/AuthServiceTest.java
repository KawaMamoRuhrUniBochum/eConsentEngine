package org.example.app.auth;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AuthServiceTest {
    static final String PW = "correct horse battery";

    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-19T08:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    final TestClock clock = new TestClock();
    final InMemoryUserStore users = new InMemoryUserStore();
    final InMemoryAuthSessionStore sessions = new InMemoryAuthSessionStore();
    final InMemoryAuditStore auditStore = new InMemoryAuditStore();
    final AuditService audit = new AuditService(auditStore, clock);
    final AuthSettings settings = new AuthSettings("local", 3, Duration.ofMinutes(15), Duration.ofMinutes(30), Duration.ofHours(12), false, null, 1000);
    final AuthService auth = new AuthService(users, sessions, audit, new PasswordHasher(1000), settings, clock);

    AppUser admin() { return auth.createUser("test", "alice", "Alice Admin", EnumSet.of(Role.ADMIN, Role.DOCTOR), PW, false, "1.1.1.1"); }

    long count(String action, String outcome) {
        return auditStore.count(new AuditStore.Query(null, null, null, action, outcome, 10, 0));
    }

    @Test void loginWithRightPasswordGivesSessionAndAuditLine() {
        admin();
        AuthService.Login l = auth.login("alice", PW, "1.1.1.1");
        assertNotNull(l.token());
        assertEquals(43, l.token().length());                               // 32 random bytes, url-safe base64
        assertNotNull(l.principal().csrfToken());
        assertTrue(l.principal().has(Role.ADMIN));
        assertEquals(1L, count("auth.login", "SUCCESS"));
        assertTrue(auth.authenticate(l.token()).isPresent());
    }

    @Test void userNameIsNotCaseSensitive() {
        admin();
        assertNotNull(auth.login("ALICE", PW, null).token());
    }

    @Test void theTokenIsNotStoredInPlainText() {
        admin();
        AuthService.Login l = auth.login("alice", PW, null);
        assertTrue(sessions.find(l.token()).isEmpty());
        assertTrue(sessions.find(AuthService.tokenHash(l.token())).isPresent());
    }

    @Test void wrongPasswordAndUnknownUserGiveTheSameMessage() {
        admin();
        AuthException a = assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        AuthException b = assertThrows(AuthException.class, () -> auth.login("nobody", "wrong-password-1", null));
        assertEquals(AuthException.Kind.BAD_CREDENTIALS, a.getKind());
        assertEquals(a.getMessage(), b.getMessage());
        assertEquals(2L, count("auth.login", "DENIED"));
    }

    @Test void lockoutAfterMaxFailuresEvenForTheRightPassword() {
        admin();
        for (int i = 0; i < 3; i++) assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        AuthException e = assertThrows(AuthException.class, () -> auth.login("alice", PW, null));
        assertEquals(AuthException.Kind.LOCKED, e.getKind());
        clock.advance(Duration.ofMinutes(16));
        assertNotNull(auth.login("alice", PW, null).token());
    }

    @Test void successfulLoginResetsTheFailureCounter() {
        admin();
        assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        auth.login("alice", PW, null);
        assertEquals(0, users.findByUsername("alice").get().failedLogins());
        assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        assertNotNull(auth.login("alice", PW, null));      // not locked: counter started again
    }

    @Test void adminCanUnlock() {
        AppUser u = admin();
        for (int i = 0; i < 3; i++) assertThrows(AuthException.class, () -> auth.login("alice", "wrong-password-1", null));
        auth.unlock("root", u.id(), null);
        assertNotNull(auth.login("alice", PW, null));
    }

    @Test void disabledUserCannotLogInAndLosesSessions() {
        AppUser u = admin();
        auth.createUser("t", "bob", "Bob", EnumSet.of(Role.ADMIN), PW + "1", false, null);   // a second admin
        AuthService.Login l = auth.login("alice", PW, null);
        auth.updateUser("bob", "other", u.id(), "Alice", Set.of(Role.ADMIN), false, null);
        assertTrue(auth.authenticate(l.token()).isEmpty());
        assertEquals(AuthException.Kind.DISABLED, assertThrows(AuthException.class, () -> auth.login("alice", PW, null)).getKind());
    }

    @Test void idleTimeoutEndsTheSessionAndActivityRenewsIt() {
        admin();
        AuthService.Login l = auth.login("alice", PW, null);
        clock.advance(Duration.ofMinutes(20));
        assertTrue(auth.authenticate(l.token()).isPresent());           // renews
        clock.advance(Duration.ofMinutes(20));
        assertTrue(auth.authenticate(l.token()).isPresent());           // 20 min since last use, still fine
        clock.advance(Duration.ofMinutes(31));
        assertTrue(auth.authenticate(l.token()).isEmpty());
        assertTrue(auth.authenticate(l.token()).isEmpty());             // and stays gone
    }

    @Test void absoluteTimeoutEndsTheSessionDespiteActivity() {
        admin();
        AuthService.Login l = auth.login("alice", PW, null);
        for (int i = 0; i < 23; i++) { clock.advance(Duration.ofMinutes(29)); assertTrue(auth.authenticate(l.token()).isPresent(), "step " + i); }
        clock.advance(Duration.ofMinutes(29));   // 24 * 29 = 696 min = 11.6 h
        assertTrue(auth.authenticate(l.token()).isPresent());
        clock.advance(Duration.ofMinutes(29));   // 725 min > 720
        assertTrue(auth.authenticate(l.token()).isEmpty());
    }

    @Test void logoutEndsTheSession() {
        admin();
        AuthService.Login l = auth.login("alice", PW, null);
        auth.logout(l.token(), null);
        assertTrue(auth.authenticate(l.token()).isEmpty());
        assertEquals(1L, count("auth.logout", "SUCCESS"));
    }

    @Test void garbageTokensAreRejected() {
        assertTrue(auth.authenticate(null).isEmpty());
        assertTrue(auth.authenticate("").isEmpty());
        assertTrue(auth.authenticate("abc").isEmpty());
    }

    @Test void passwordChangeNeedsOldPasswordAndPolicy() {
        AppUser u = admin();
        AuthService.Login l = auth.login("alice", PW, null);
        assertEquals(AuthException.Kind.PASSWORD_POLICY, assertThrows(AuthException.class,
                () -> auth.changeOwnPassword(u.id(), "wrong", "a-very-long-new-password", AuthService.tokenHash(l.token()), null)).getKind());
        assertEquals(AuthException.Kind.PASSWORD_POLICY, assertThrows(AuthException.class,
                () -> auth.changeOwnPassword(u.id(), PW, "short", AuthService.tokenHash(l.token()), null)).getKind());
        auth.changeOwnPassword(u.id(), PW, "a-very-long-new-password", AuthService.tokenHash(l.token()), null);
        assertTrue(auth.authenticate(l.token()).isPresent(), "the session that changed it stays");
        assertThrows(AuthException.class, () -> auth.login("alice", PW, null));
        assertNotNull(auth.login("alice", "a-very-long-new-password", null));
    }

    @Test void passwordChangeSignsOutOtherSessions() {
        AppUser u = admin();
        AuthService.Login a = auth.login("alice", PW, null);
        AuthService.Login b = auth.login("alice", PW, null);
        auth.changeOwnPassword(u.id(), PW, "a-very-long-new-password", AuthService.tokenHash(a.token()), null);
        assertTrue(auth.authenticate(a.token()).isPresent());
        assertTrue(auth.authenticate(b.token()).isEmpty());
    }

    @Test void adminResetForcesChangeAndSignsOut() {
        AppUser u = admin();
        AuthService.Login l = auth.login("alice", PW, null);
        auth.resetPassword("root", u.id(), "another-long-password", null);
        assertTrue(auth.authenticate(l.token()).isEmpty());
        AuthService.Login n = auth.login("alice", "another-long-password", null);
        assertTrue(n.principal().mustChangePassword());
    }

    @Test void passwordPolicy() {
        assertThrows(AuthException.class, () -> PasswordPolicy.check("short", "x"));
        assertThrows(AuthException.class, () -> PasswordPolicy.check("aaaaaaaaaaaaaaaa", "x"));
        assertThrows(AuthException.class, () -> PasswordPolicy.check("my-alice-password-1", "alice"));
        assertThrows(AuthException.class, () -> PasswordPolicy.check(null, "x"));
        assertDoesNotThrow(() -> PasswordPolicy.check("correct horse battery", "alice"));
    }

    @Test void createUserValidates() {
        assertThrows(AuthException.class, () -> auth.createUser("t", "a b", "X", Set.of(Role.STAFF), PW, true, null));
        assertThrows(AuthException.class, () -> auth.createUser("t", "ok-name", "", Set.of(Role.STAFF), PW, true, null));
        assertThrows(AuthException.class, () -> auth.createUser("t", "ok-name", "X", Set.of(), PW, true, null));
        assertThrows(AuthException.class, () -> auth.createUser("t", "ok-name", "X", Set.of(Role.STAFF), "short", true, null));
        auth.createUser("t", "ok-name", "X", Set.of(Role.STAFF), PW, true, null);
        assertEquals(AuthException.Kind.CONFLICT, assertThrows(AuthException.class,
                () -> auth.createUser("t", "OK-Name", "Y", Set.of(Role.STAFF), PW, true, null)).getKind());
    }

    @Test void lastAdministratorCannotBeRemovedOrDisabled() {
        AppUser a = admin();
        AuthException e1 = assertThrows(AuthException.class, () -> auth.updateUser("other", "other-id", a.id(), "Alice", Set.of(Role.STAFF), true, null));
        assertEquals(AuthException.Kind.CONFLICT, e1.getKind());
        assertThrows(AuthException.class, () -> auth.updateUser("other", "other-id", a.id(), "Alice", Set.of(Role.ADMIN), false, null));
        AppUser b = auth.createUser("t", "bob", "Bob", Set.of(Role.ADMIN), PW + "x", false, null);
        auth.updateUser("bob", b.id(), a.id(), "Alice", Set.of(Role.STAFF), true, null);       // fine, Bob remains
        assertThrows(AuthException.class, () -> auth.updateUser("bob", b.id(), b.id(), "Bob", Set.of(Role.STAFF), true, null)); // self + last admin
    }

    @Test void nobodyCanDisableOrDemoteThemselves() {
        AppUser a = admin();
        auth.createUser("t", "bob", "Bob", Set.of(Role.ADMIN), PW + "x", false, null);
        AuthException e = assertThrows(AuthException.class, () -> auth.updateUser("alice", a.id(), a.id(), "Alice", Set.of(Role.STAFF), true, null));
        assertEquals(AuthException.Kind.CONFLICT, e.getKind());
    }

    @Test void changingRolesSignsTheUserOut() {
        AppUser a = admin();
        AppUser b = auth.createUser("t", "bob", "Bob", Set.of(Role.STAFF), PW + "x", false, null);
        AuthService.Login l = auth.login("bob", PW + "x", null);
        auth.updateUser("alice", a.id(), b.id(), "Bob", Set.of(Role.DOCTOR), true, null);
        assertTrue(auth.authenticate(l.token()).isEmpty());
    }

    @Test void bootstrapCreatesOneAdminOnlyWhenEmpty() {
        String pw = auth.bootstrapAdmin(null);
        assertNotNull(pw);
        assertTrue(pw.length() >= 20);
        AppUser u = users.findByUsername("admin").orElseThrow();
        assertTrue(u.has(Role.ADMIN) && u.has(Role.STAFF) && u.has(Role.DOCTOR));
        assertTrue(u.mustChangePassword());
        assertNull(auth.bootstrapAdmin(null));
        assertEquals(1, users.findAll().size());
        assertTrue(auth.login("admin", pw, null).principal().mustChangePassword());
    }

    @Test void bootstrapUsesConfiguredPassword() {
        assertEquals("my-first-password-1", auth.bootstrapAdmin("my-first-password-1"));
        assertNotNull(auth.login("admin", "my-first-password-1", null));
    }

    @Test void hasherFormatAndRehash() {
        PasswordHasher h = new PasswordHasher(1000);
        String s = h.hash("x-password-123");
        assertTrue(s.startsWith("pbkdf2-sha256$1000$"));
        assertTrue(h.verify("x-password-123", s));
        assertFalse(h.verify("x-password-124", s));
        assertFalse(h.verify("x", "garbage"));
        assertFalse(h.needsRehash(s));
        assertTrue(new PasswordHasher(2000).needsRehash(s));
        assertNotEquals(s, h.hash("x-password-123"));
    }
}
