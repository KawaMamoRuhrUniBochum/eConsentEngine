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
    public synchronized Optional<StoredConsent> attachCountersignature(String consentId, org.example.app.domain.Countersignature cs) {
        StoredConsent existing = byId.get(consentId);
        if (existing == null) return Optional.empty();
        if (existing.getCountersignature() != null) return Optional.of(existing);
        StoredConsent updated = existing.withCountersignature(cs);
        byId.put(consentId, updated);
        bySession.put(updated.getSessionId(), updated);
        return Optional.of(updated);
    }

    @Override
    public java.util.List<StoredConsent> findAll() { return new java.util.ArrayList<>(byId.values()); }

    @Override
    public Optional<StoredConsent> find(String id) { return Optional.ofNullable(byId.get(id)); }

    @Override
    public Optional<StoredConsent> findBySession(String sessionId) { return Optional.ofNullable(bySession.get(sessionId)); }
}
