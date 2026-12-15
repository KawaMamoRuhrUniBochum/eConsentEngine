package org.example.app.store;

import org.example.app.domain.StoredConsent;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps everything in memory. Data is lost on restart. */
public class InMemoryConsentStore implements ConsentStore {

    private final Map<String, StoredConsent> byId = new ConcurrentHashMap<>();
    private final Map<String, StoredConsent> bySession = new ConcurrentHashMap<>();

    @Override
    public synchronized StoredConsent saveIfSessionHasNone(StoredConsent consent) {
        StoredConsent existing = bySession.get(consent.getSessionId());
        if (existing != null) return existing;
        bySession.put(consent.getSessionId(), consent);
        byId.put(consent.getId(), consent);
        return consent;
    }

    @Override
    public Optional<StoredConsent> find(String id) { return Optional.ofNullable(byId.get(id)); }

    @Override
    public Optional<StoredConsent> findBySession(String sessionId) { return Optional.ofNullable(bySession.get(sessionId)); }
}
