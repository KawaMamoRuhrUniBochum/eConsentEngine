package org.example.app.auth;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;

/** Bearer token in, signed-in person out. Roles come from the token (Keycloak realm roles) through the role map. */
public class OidcAuthenticator {
    private static final Logger LOG = Logger.getLogger(OidcAuthenticator.class.getName());

    private final JwtValidator validator;
    private final OidcSettings settings;
    private final AuditService audit;
    /** Sessions of the identity provider seen so far (bounded), to write one "login" line per session into the audit log. */
    private final Map<String, Boolean> seen = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 10_000; }
    };

    public OidcAuthenticator(JwtValidator validator, OidcSettings settings, AuditService audit) {
        this.validator = validator;
        this.settings = settings;
        this.audit = audit;
    }

    public Optional<CurrentUser.Principal> authenticate(String bearer, String ip) {
        if (bearer == null || bearer.isBlank()) return Optional.empty();
        JsonNode c;
        try {
            c = validator.validate(bearer);
        } catch (JwtException e) {
            LOG.warning("Keycloak token refused: " + e.getMessage());
            return Optional.empty();
        }
        Set<Role> roles = rolesOf(c);
        String sub = c.path("sub").asText();
        String username = firstText(c, settings.usernameClaim(), "preferred_username", "email", "sub");
        String display = firstText(c, settings.nameClaim(), "name", "preferred_username");
        if (display.isBlank()) display = username;
        String session = c.path("sid").asText(c.path("jti").asText(sub));
        boolean first;
        synchronized (seen) { first = seen.put(session, Boolean.TRUE) == null; }
        if (first) {
            audit.log(username, rolesText(roles), "auth.login", "user", username, AuditService.SUCCESS, ip,
                    "OIDC, " + (roles.isEmpty() ? "no application role in the token" : "session " + shorten(session)));
        }
        return Optional.of(new CurrentUser.Principal(sub, username, display, roles, null, false, AuthSettings.OIDC));
    }

    Set<Role> rolesOf(JsonNode c) {
        Set<Role> out = EnumSet.noneOf(Role.class);
        JsonNode node = c;
        for (String p : settings.rolesClaim().split("\\.")) node = node.path(p);
        if (node.isTextual()) node = new com.fasterxml.jackson.databind.ObjectMapper().createArrayNode().add(node.asText());
        for (JsonNode r : node) {
            Role m = settings.roleMap().get(r.asText());
            if (m != null) out.add(m);
        }
        return out;
    }

    private static String firstText(JsonNode c, String... names) {
        for (String n : names) {
            if (n != null && !n.isBlank() && c.path(n).isTextual() && !c.path(n).asText().isBlank()) return c.path(n).asText();
        }
        return "";
    }

    private static String rolesText(Set<Role> roles) { return roles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")); }
    private static String shorten(String s) { return s.length() > 8 ? s.substring(0, 8) : s; }
}
