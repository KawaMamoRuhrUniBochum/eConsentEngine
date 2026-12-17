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

    /** All consents, in no particular order. */
    java.util.List<StoredConsent> findAll();

    /**
     * Sets the countersignature unless there is one already. Atomic.
     *
     * @return the consent as stored afterwards: the one with the new countersignature, or, when another
     *         countersignature was there first, that one unchanged. Empty if the consent does not exist.
     */
    Optional<StoredConsent> attachCountersignature(String consentId, org.example.app.domain.Countersignature cs);
}
