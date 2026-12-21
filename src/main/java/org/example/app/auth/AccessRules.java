package org.example.app.auth;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.example.app.auth.Role.ADMIN;
import static org.example.app.auth.Role.AUDITOR;
import static org.example.app.auth.Role.DOCTOR;
import static org.example.app.auth.Role.STAFF;

/**
 * Who may call what. Plain data, first matching rule wins, anything not listed is denied.
 * Path patterns: {x} = one segment, ** at the end = anything below.
 */
public final class AccessRules {
    public enum Kind { PUBLIC, AUTHENTICATED, ROLES, DENY }

    public record Decision(Kind kind, Set<Role> roles, String action, String targetType) {
        public boolean isPublic() { return kind == Kind.PUBLIC; }
    }

    private record Rule(String method, String[] pattern, Decision decision) { }

    private final List<Rule> rules = new ArrayList<>();

    public AccessRules() {
        // --- login and own account
        pub("GET", "/auth/config", "auth.config", "user");
        pub("POST", "/auth/login", "auth.login", "user");
        auth("POST", "/auth/logout", "auth.logout", "user");
        auth("GET", "/auth/me", "auth.me", "user");
        auth("POST", "/auth/password", "auth.password.change", "user");
        // --- patient tablet: tied to one session id, no login
        pub("GET", "/sessions/{id}/form", "tablet.form.view", "session");
        pub("POST", "/sessions/{id}/submission", "tablet.submit", "session");
        // --- staff workflow
        roles("POST", "/sessions", "session.start", "session", STAFF);
        roles("GET", "/sessions", "session.list", "session", STAFF, DOCTOR);
        roles("POST", "/sessions/{id}/cancel", "session.cancel", "session", STAFF);
        roles("POST", "/consents/{id}/revocation", "consent.revoke.start", "consent", STAFF);
        roles("GET", "/form-versions", "form.list", "form", STAFF, DOCTOR, ADMIN);
        roles("POST", "/form-versions", "form.upload.legacy", "form", ADMIN);
        roles("POST", "/form-versions/{id}/retire", "form.retire.legacy", "form", ADMIN);
        // --- patient lookup in the hospital system (names and birth dates travel in the body, never in the address)
        roles("GET", "/patients/config", "patient.config", "patient", STAFF);
        roles("POST", "/patients/search", "patient.search", "patient", STAFF);
        roles("POST", "/patients/consent-status", "patient.consent.status", "patient", STAFF);
        // --- consents and PDFs
        roles("GET", "/consents", "consent.list", "consent", STAFF, DOCTOR, AUDITOR);
        roles("GET", "/consents/{id}", "consent.view", "consent", STAFF, DOCTOR, AUDITOR);
        roles("GET", "/consents/{id}/document", "consent.document.view", "consent", STAFF, DOCTOR, AUDITOR);
        roles("GET", "/consents/{id}/fhir", "consent.fhir.view", "consent", STAFF, DOCTOR, AUDITOR);
        roles("GET", "/consents/{id}/pdf/info", "consent.pdf.info", "consent", STAFF, DOCTOR, AUDITOR);
        roles("GET", "/consents/{id}/pdf", "consent.pdf.download", "consent", STAFF, DOCTOR, AUDITOR);
        roles("POST", "/consents/{id}/countersignature", "consent.countersign", "consent", DOCTOR);
        roles("POST", "/documents/verify", "document.verify", "document", STAFF, DOCTOR, AUDITOR);
        // --- administration
        roles("GET", "/admin/audit", "audit.view", "audit", ADMIN, AUDITOR);
        roles("GET", "/admin/users", "user.list", "user", ADMIN);
        roles("POST", "/admin/users", "user.create", "user", ADMIN);
        roles("PUT", "/admin/users/{id}", "user.update", "user", ADMIN);
        roles("POST", "/admin/users/{id}/password", "user.password.reset", "user", ADMIN);
        roles("POST", "/admin/users/{id}/unlock", "user.unlock", "user", ADMIN);
        roles("GET", "/admin/delivery", "delivery.view", "delivery", ADMIN);
        roles("POST", "/admin/delivery/{id}/retry", "delivery.retry", "delivery", ADMIN);
        roles("POST", "/admin/delivery/test", "delivery.test", "delivery", ADMIN);
        roles("GET", "/admin/form-versions", "form.list", "form", ADMIN);
        roles("GET", "/admin/form-versions/{id}", "form.view", "form", ADMIN);
        roles("GET", "/admin/form-versions/{id}/preview", "form.preview", "form", ADMIN);
        roles("POST", "/admin/form-drafts", "form.draft.upload", "form", ADMIN);
        roles("POST", "/admin/form-versions/{id}/copy", "form.copy", "form", ADMIN);
        roles("PUT", "/admin/form-versions/{id}/validity", "form.validity.update", "form", ADMIN);
        roles("PUT", "/admin/form-versions/{id}/age-range", "form.agerange.update", "form", ADMIN);
        roles("PUT", "/admin/form-versions/{id}/signer-role", "form.signerrole.update", "form", ADMIN);
        roles("POST", "/admin/form-versions/{id}/activate", "form.activate", "form", ADMIN);
        roles("DELETE", "/admin/form-versions/{id}", "form.draft.delete", "form", ADMIN);
        roles("POST", "/admin/form-versions/{id}/retire", "form.retire", "form", ADMIN);
        roles("POST", "/admin/form-versions/{id}/reactivate", "form.reactivate", "form", ADMIN);
        roles("GET", "/admin/gics-withdrawal-templates", "withdrawal.template.view", "withdrawal-template", ADMIN);
        roles("PUT", "/admin/gics-withdrawal-templates/{slot}", "withdrawal.template.upload", "withdrawal-template", ADMIN);
        roles("DELETE", "/admin/gics-withdrawal-templates/{slot}", "withdrawal.template.delete", "withdrawal-template", ADMIN);
        roles("GET", "/admin/policy-validity", "policy.view", "policy", ADMIN);
        roles("PUT", "/admin/policy-validity", "policy.update", "policy", ADMIN);
        roles("DELETE", "/admin/policy-validity", "policy.delete", "policy", ADMIN);
        roles("GET", "/admin/policy-validity/export", "policy.export", "policy", ADMIN);
        roles("POST", "/admin/policy-validity/import", "policy.import", "policy", ADMIN);
        // --- developer tools: only administrators
        roles("GET", "/swagger-ui/**", "docs.view", "docs", ADMIN);
        roles("GET", "/v3/api-docs/**", "docs.view", "docs", ADMIN);
        roles("GET", "/swagger-ui.html", "docs.view", "docs", ADMIN);
    }

    public Decision decide(String method, String path) {
        String m = method == null ? "" : method.toUpperCase();
        String[] segs = split(path);
        for (Rule r : rules) {
            if ((r.method.equals(m) || (r.method.equals("GET") && m.equals("HEAD"))) && matches(r.pattern, segs)) return r.decision;
        }
        return new Decision(Kind.DENY, Set.of(), "denied", "path");
    }

    /** Identifier in the path that the rule names with {id}, for the audit log. */
    public static String idOf(String path) {
        String[] s = split(path);
        // /consents/<id>..., /sessions/<id>..., /admin/users/<id>..., /admin/form-versions/<id>...
        if (s.length >= 2 && (s[0].equals("consents") || s[0].equals("sessions") || s[0].equals("form-versions"))) return s[1];
        if (s.length >= 3 && s[0].equals("admin") && (s[1].equals("users") || s[1].equals("form-versions") || s[1].equals("delivery") || s[1].equals("gics-withdrawal-templates"))) {
            return s[2].equals("test") ? null : s[2];
        }
        return null;
    }

    private void pub(String m, String p, String a, String t) { rules.add(new Rule(m, split(p), new Decision(Kind.PUBLIC, Set.of(), a, t))); }
    private void auth(String m, String p, String a, String t) { rules.add(new Rule(m, split(p), new Decision(Kind.AUTHENTICATED, Set.of(), a, t))); }
    private void roles(String m, String p, String a, String t, Role... r) {
        rules.add(new Rule(m, split(p), new Decision(Kind.ROLES, EnumSet.copyOf(List.of(r)), a, t)));
    }

    private static String[] split(String path) {
        String p = path == null ? "" : path;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? new String[0] : p.split("/+");
    }

    private static boolean matches(String[] pat, String[] segs) {
        for (int i = 0; i < pat.length; i++) {
            if (pat[i].equals("**")) return true;
            if (i >= segs.length) return false;
            if (!(pat[i].startsWith("{") && pat[i].endsWith("}")) && !pat[i].equals(segs[i])) return false;
        }
        return pat.length == segs.length;
    }
}
