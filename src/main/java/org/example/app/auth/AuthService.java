package org.example.app.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.example.app.auth.AuthException.Kind;

/** Local users: sign in and out, sessions with idle and absolute timeout, lockout, user administration. */
public class AuthService {
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._@-]{3,64}");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Result of a successful login: the cookie value (only shown once) and who signed in. */
    public record Login(String token, CurrentUser.Principal principal) { }

    private final UserStore users;
    private final AuthSessionStore sessions;
    private final AuditService audit;
    private final PasswordHasher hasher;
    private final AuthSettings settings;
    private final Clock clock;
    private final String dummyHash;

    public AuthService(UserStore users, AuthSessionStore sessions, AuditService audit, PasswordHasher hasher, AuthSettings settings, Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
        this.hasher = hasher;
        this.settings = settings;
        this.clock = clock;
        this.dummyHash = hasher.hash("dummy-password-for-timing");
    }

    // ---------------------------------------------------------------- login / logout

    public Login login(String username, String password, String ip) {
        Instant now = clock.instant();
        Optional<AppUser> found = username == null ? Optional.empty() : users.findByUsername(username.trim());
        if (found.isEmpty()) {
            hasher.verify(password == null ? "" : password, dummyHash);          // same time as a real check
            audit.log(username, "", "auth.login", "user", username, AuditService.DENIED, ip, "unknown user");
            throw new AuthException(Kind.BAD_CREDENTIALS, "User name or password is wrong.");
        }
        AppUser u = found.get();
        if (u.isLockedAt(now)) {
            audit.log(u.username(), rolesOf(u), "auth.login", "user", u.username(), AuditService.DENIED, ip, "locked");
            throw new AuthException(Kind.LOCKED, "Too many failed logins. Try again later or ask an administrator.");
        }
        boolean ok = password != null && hasher.verify(password, u.passwordHash());
        if (!ok) {
            int n = u.failedLogins() + 1;
            boolean lock = n >= settings.maxFailedLogins();
            users.save(u.withFailedLogin(lock ? 0 : n, lock ? now.plus(settings.lockDuration()) : u.lockedUntil()));
            audit.log(u.username(), rolesOf(u), "auth.login", "user", u.username(), AuditService.DENIED, ip,
                    lock ? "wrong password, account locked" : "wrong password (" + n + ")");
            throw new AuthException(Kind.BAD_CREDENTIALS, "User name or password is wrong.");
        }
        if (!u.enabled()) {
            audit.log(u.username(), rolesOf(u), "auth.login", "user", u.username(), AuditService.DENIED, ip, "disabled");
            throw new AuthException(Kind.DISABLED, "This account is disabled.");
        }
        u = users.findById(u.id()).orElse(u);
        users.save(u.withSuccessfulLogin(now, hasher.needsRehash(u.passwordHash()) ? hasher.hash(password) : null));
        u = users.findById(u.id()).orElse(u);
        sessions.deleteExpired(now);
        String token = randomToken();
        String csrf = randomToken();
        sessions.save(new AuthSession(sha256(token), u.id(), csrf, now, now.plus(settings.absoluteTimeout()), now));
        audit.log(u.username(), rolesOf(u), "auth.login", "user", u.username(), AuditService.SUCCESS, ip, null);
        return new Login(token, principalOf(u, csrf));
    }

    /** Looks up the login behind a cookie value; renews the idle timer. Empty when missing, expired, or the user is gone/disabled. */
    public Optional<CurrentUser.Principal> authenticate(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        String hash = sha256(token);
        Optional<AuthSession> s = sessions.find(hash);
        if (s.isEmpty()) return Optional.empty();
        Instant now = clock.instant();
        AuthSession a = s.get();
        if (!now.isBefore(a.expiresAt()) || !now.isBefore(a.lastSeenAt().plus(settings.idleTimeout()))) {
            sessions.delete(hash);
            return Optional.empty();
        }
        Optional<AppUser> u = users.findById(a.userId());
        if (u.isEmpty() || !u.get().enabled()) {
            sessions.delete(hash);
            return Optional.empty();
        }
        if (now.isAfter(a.lastSeenAt().plusSeconds(30))) sessions.touch(hash, now);   // one write per 30 s at most
        return Optional.of(principalOf(u.get(), a.csrfToken()));
    }

    public void logout(String token, String ip) {
        if (token == null || token.isBlank()) return;
        String hash = sha256(token);
        Optional<AuthSession> s = sessions.find(hash);
        sessions.delete(hash);
        s.flatMap(a -> users.findById(a.userId())).ifPresent(u ->
                audit.log(u.username(), rolesOf(u), "auth.logout", "user", u.username(), AuditService.SUCCESS, ip, null));
    }

    // ---------------------------------------------------------------- own password

    public void changeOwnPassword(String userId, String oldPassword, String newPassword, String keepTokenHash, String ip) {
        AppUser u = users.findById(userId).orElseThrow(() -> new AuthException(Kind.FORBIDDEN, "Unknown user."));
        if (oldPassword == null || !hasher.verify(oldPassword, u.passwordHash())) {
            audit.log(u.username(), rolesOf(u), "auth.password.change", "user", u.username(), AuditService.DENIED, ip, "old password wrong");
            throw new AuthException(Kind.PASSWORD_POLICY, "The current password is wrong.");
        }
        PasswordPolicy.check(newPassword, u.username());
        if (newPassword.equals(oldPassword)) throw new AuthException(Kind.PASSWORD_POLICY, "The new password must differ from the old one.");
        users.save(u.withPassword(hasher.hash(newPassword), false));
        revokeSessionsExcept(u.id(), keepTokenHash);
        audit.log(u.username(), rolesOf(u), "auth.password.change", "user", u.username(), AuditService.SUCCESS, ip, null);
    }

    /** Hash of a cookie value, for {@link #changeOwnPassword} to keep the current login. */
    public static String tokenHash(String token) { return token == null ? null : sha256(token); }

    // ---------------------------------------------------------------- administration

    public List<AppUser> listUsers() { return users.findAll(); }

    public AppUser createUser(String actor, String username, String displayName, Set<Role> roles, String password, boolean mustChange, String ip) {
        String name = username == null ? "" : username.trim();
        if (!USERNAME.matcher(name).matches()) throw new AuthException(Kind.CONFLICT, "User name: 3-64 characters, letters, digits and . _ @ - only.");
        if (displayName == null || displayName.isBlank()) throw new AuthException(Kind.CONFLICT, "The display name is required.");
        if (roles == null || roles.isEmpty()) throw new AuthException(Kind.CONFLICT, "At least one role is required.");
        PasswordPolicy.check(password, name);
        AppUser u = new AppUser(UUID.randomUUID().toString(), name, displayName.trim(), hasher.hash(password), roles, true, mustChange, 0, null,
                clock.instant(), null);
        users.save(u);
        audit.log(actor, null, "user.create", "user", name, AuditService.SUCCESS, ip, "roles=" + rolesOf(u));
        return u;
    }

    public AppUser updateUser(String actor, String actorId, String userId, String displayName, Set<Role> roles, boolean enabled, String ip) {
        AppUser u = users.findById(userId).orElseThrow(() -> new AuthException(Kind.CONFLICT, "Unknown user."));
        if (roles == null || roles.isEmpty()) throw new AuthException(Kind.CONFLICT, "At least one role is required.");
        if (displayName == null || displayName.isBlank()) throw new AuthException(Kind.CONFLICT, "The display name is required.");
        boolean losesAdmin = u.enabled() && u.has(Role.ADMIN) && (!enabled || !roles.contains(Role.ADMIN));
        if (losesAdmin) {
            if (u.id().equals(actorId)) throw new AuthException(Kind.CONFLICT, "You cannot remove your own administrator rights or disable yourself.");
            requireAnotherAdmin(u.id());
        }
        AppUser n = u.withProfile(displayName.trim(), roles, enabled);
        users.save(n);
        if (!enabled) sessions.deleteByUser(u.id());
        else if (!roles.equals(u.roles())) sessions.deleteByUser(u.id());          // new rights need a new login
        audit.log(actor, null, "user.update", "user", u.username(), AuditService.SUCCESS, ip,
                "roles=" + rolesOf(n) + ", enabled=" + enabled);
        return n;
    }

    public void resetPassword(String actor, String userId, String newPassword, String ip) {
        AppUser u = users.findById(userId).orElseThrow(() -> new AuthException(Kind.CONFLICT, "Unknown user."));
        PasswordPolicy.check(newPassword, u.username());
        users.save(u.withPassword(hasher.hash(newPassword), true));
        sessions.deleteByUser(u.id());
        audit.log(actor, null, "user.password.reset", "user", u.username(), AuditService.SUCCESS, ip, null);
    }

    public void unlock(String actor, String userId, String ip) {
        AppUser u = users.findById(userId).orElseThrow(() -> new AuthException(Kind.CONFLICT, "Unknown user."));
        users.save(u.unlocked());
        audit.log(actor, null, "user.unlock", "user", u.username(), AuditService.SUCCESS, ip, null);
    }

    /** Creates the first administrator when there is no user at all. @return the password that was set, or null if nothing was created */
    public String bootstrapAdmin(String configuredPassword) {
        if (!users.findAll().isEmpty()) return null;
        String pw = configuredPassword != null && !configuredPassword.isBlank() ? configuredPassword : randomPassword();
        PasswordPolicy.check(pw, "admin");
        users.save(new AppUser(UUID.randomUUID().toString(), "admin", "Administrator", hasher.hash(pw),
                EnumSet.of(Role.ADMIN, Role.STAFF, Role.DOCTOR), true, true, 0, null, clock.instant(), null));
        audit.log("system", null, "user.bootstrap", "user", "admin", AuditService.SUCCESS, null, "first administrator created");
        return pw;
    }

    // ---------------------------------------------------------------- helpers

    private void requireAnotherAdmin(String exceptId) {
        boolean other = users.findAll().stream().anyMatch(x -> !x.id().equals(exceptId) && x.enabled() && x.has(Role.ADMIN));
        if (!other) throw new AuthException(Kind.CONFLICT, "There must always be at least one enabled administrator.");
    }

    private void revokeSessionsExcept(String userId, String keepHash) {
        if (keepHash == null) { sessions.deleteByUser(userId); return; }
        Optional<AuthSession> keep = sessions.find(keepHash);
        sessions.deleteByUser(userId);
        keep.ifPresent(sessions::save);
    }

    private static CurrentUser.Principal principalOf(AppUser u, String csrf) {
        return new CurrentUser.Principal(u.id(), u.username(), u.displayName(), u.roles(), csrf, u.mustChangePassword(), AuthSettings.LOCAL);
    }

    public static String rolesOf(AppUser u) {
        return u.roles().stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(","));
    }

    private static String randomToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String randomPassword() {
        byte[] b = new byte[18];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

}
