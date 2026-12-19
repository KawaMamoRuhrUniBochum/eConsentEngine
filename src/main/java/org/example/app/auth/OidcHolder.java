package org.example.app.auth;

/** The OIDC objects when econsent.auth.mode=oidc, otherwise both are null. */
public record OidcHolder(OidcSettings settings, OidcAuthenticator authenticator) {
    public boolean active() { return authenticator != null; }
}
