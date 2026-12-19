package org.example.app.auth;

import java.security.PublicKey;

/** Where the signing keys of the identity provider come from. */
public interface JwkSource {
    /** The key with this id (kid), or null when the provider does not know it. */
    PublicKey key(String kid);
}
