package org.example.app.store;

import org.example.app.domain.StoredConsent;

import java.util.Optional;

public interface ConsentStore {

    /**
     * Stores the consent unless the session already has one. Atomic: when two submissions for the same
     * session arrive at the same time, exactly one is stored.
     *
     * @return the consent that is now stored for the session. The given one if it was stored, otherwise the earlier one.
     */
    StoredConsent saveIfSessionHasNone(StoredConsent consent);

    Optional<StoredConsent> find(String id);

    Optional<StoredConsent> findBySession(String sessionId);
}
