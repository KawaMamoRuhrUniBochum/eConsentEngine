package org.example.app.auth;

import java.time.Duration;
import java.util.Map;

/**
 * econsent.auth.oidc.*. The issuer is the "iss" of the tokens (for Keycloak http://host:8180/realms/econsent).
 * authority is what the browser uses to log in (normally the same). rolesClaim is a dotted path such as realm_access.roles.
 */
public record OidcSettings(String issuerUri, String jwksUri, String authority, String clientId, String audience, String scope,
                           String rolesClaim, Map<String, Role> roleMap, String usernameClaim, String nameClaim, Duration clockSkew) {
    public static final String DEFAULT_ROLES_CLAIM = "realm_access.roles";

    /** Role names in Keycloak that map to the application roles; the default is the same names in lower case, econsent-admin ... */
    public static Map<String, Role> defaultRoleMap() {
        Map<String, Role> m = new java.util.LinkedHashMap<>();
        for (Role r : Role.values()) {
            m.put(r.name(), r);
            m.put(r.name().toLowerCase(java.util.Locale.ROOT), r);
            m.put("econsent-" + r.name().toLowerCase(java.util.Locale.ROOT), r);
        }
        return m;
    }
}
