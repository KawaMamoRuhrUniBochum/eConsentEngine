package org.example.app.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The decision for one request: who is it, may they do this, is the CSRF token right. No servlet classes here, so it is
 * unit-tested. {@link AuthFilter} only passes the request data in and writes the answer out.
 */
public class RequestGate {
    /** status 0 = let it pass; otherwise answer with this HTTP status and code/message. */
    public record Result(int status, String code, String message, CurrentUser.Principal principal, AccessRules.Decision decision) {
        public boolean allowed() { return status == 0; }
    }

    public static final String COOKIE = "econsent_session";
    public static final String CSRF_HEADER = "X-CSRF-Token";
    private static final Set<String> NOT_LOGGED = Set.of("auth.me", "delivery.view");

    private final AuthSettings settings;
    private final AuthService auth;
    private final AccessRules rules;
    private final AuditService audit;
    private final OidcAuthenticator oidc;

    public RequestGate(AuthSettings settings, AuthService auth, AccessRules rules, AuditService audit) {
        this(settings, auth, rules, audit, null);
    }

    /** oidc may be null unless the mode is oidc (Bearer token of Keycloak instead of the login cookie). */
    public RequestGate(AuthSettings settings, AuthService auth, AccessRules rules, AuditService audit, OidcAuthenticator oidc) {
        this.settings = settings;
        this.auth = auth;
        this.rules = rules;
        this.audit = audit;
        this.oidc = oidc;
    }

    public Result check(String method, String path, String cookieToken, String csrfHeader, String ip) {
        return check(method, path, cookieToken, csrfHeader, null, ip);
    }

    public Result check(String method, String path, String cookieToken, String csrfHeader, String bearerToken, String ip) {
        AccessRules.Decision d = rules.decide(method, path);
        if (AuthSettings.OFF.equals(settings.mode())) {
            CurrentUser.Principal dev = new CurrentUser.Principal("auth-off", "auth-off", "Login switched off",
                    EnumSet.allOf(Role.class), null, false, AuthSettings.OFF);
            return d.kind() == AccessRules.Kind.DENY ? deny(d, dev, 404, "NOT_FOUND", "No such endpoint.", method, path, ip) : new Result(0, null, null, dev, d);
        }
        boolean oidcMode = AuthSettings.OIDC.equals(settings.mode());
        Optional<CurrentUser.Principal> p = oidcMode && oidc != null ? oidc.authenticate(bearerToken, ip) : auth.authenticate(cookieToken);
        if (d.kind() == AccessRules.Kind.PUBLIC) return new Result(0, null, null, p.orElse(null), d);
        if (oidcMode && d.kind() != AccessRules.Kind.DENY && (d.action().startsWith("user.") || d.action().equals("auth.password.change"))) {
            return new Result(404, "NOT_FOUND", "Users and passwords are managed in Keycloak.", p.orElse(null), d);
        }

        if (p.isEmpty()) {
            if (!"auth.me".equals(d.action())) log(null, d, method, path, AuditService.DENIED, ip, "not signed in");
            return new Result(401, "UNAUTHENTICATED", "Please sign in.", null, d);
        }
        CurrentUser.Principal u = p.get();
        if (d.kind() == AccessRules.Kind.DENY) return deny(d, u, 404, "NOT_FOUND", "No such endpoint.", method, path, ip);
        if (u.mustChangePassword() && !d.action().startsWith("auth.")) {
            log(u, d, method, path, AuditService.DENIED, ip, "password change required");
            return new Result(403, "PASSWORD_CHANGE_REQUIRED", "You must set a new password first.", u, d);
        }
        if (!oidcMode && !isSafe(method) && !csrfOk(u.csrfToken(), csrfHeader)) {   // a Bearer token is not sent by the browser on its own: no CSRF
            log(u, d, method, path, AuditService.DENIED, ip, "csrf token missing or wrong");
            return new Result(403, "CSRF", "The request was refused (CSRF token missing or wrong). Reload the page.", u, d);
        }
        if (d.kind() == AccessRules.Kind.ROLES && u.roles().stream().noneMatch(d.roles()::contains)) {
            log(u, d, method, path, AuditService.DENIED, ip, "role missing, needs one of " + d.roles());
            return new Result(403, "FORBIDDEN", "Your role is not allowed to do this.", u, d);
        }
        return new Result(0, null, null, u, d);
    }

    /** Called after the request was handled. */
    public void completed(Result r, String method, String path, int httpStatus, String ip) {
        if (r == null || !r.allowed() || r.decision() == null) return;
        String action = r.decision().action();
        if (NOT_LOGGED.contains(action)) return;
        if (action.startsWith("auth.")) return;               // login, logout and password change log themselves
        boolean ok = httpStatus < 400;
        CurrentUser.Principal u = r.principal();
        String actor = u != null ? u.username() : (action.startsWith("tablet.") ? "tablet" : "anonymous");
        String detail = (ok ? null : "HTTP " + httpStatus) ;
        audit.log(actor, u == null ? "" : rolesText(u.roles()), action, r.decision().targetType(), AccessRules.idOf(path),
                ok ? AuditService.SUCCESS : AuditService.FAILURE, ip, detail);
    }

    private Result deny(AccessRules.Decision d, CurrentUser.Principal u, int status, String code, String msg, String method, String path, String ip) {
        log(u, d, method, path, AuditService.DENIED, ip, "no rule for " + method + " " + path);
        return new Result(status, code, msg, u, d);
    }

    private void log(CurrentUser.Principal u, AccessRules.Decision d, String method, String path, String outcome, String ip, String detail) {
        String action = d.kind() == AccessRules.Kind.DENY ? "access.unknown" : d.action();
        audit.log(u == null ? "anonymous" : u.username(), u == null ? "" : rolesText(u.roles()), action, d.targetType(),
                AccessRules.idOf(path), outcome, ip, detail);
    }

    static String rolesText(Set<Role> roles) { return roles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")); }

    private static boolean isSafe(String m) { return "GET".equalsIgnoreCase(m) || "HEAD".equalsIgnoreCase(m); }

    private static boolean csrfOk(String expected, String given) {
        if (expected == null || given == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }
}
