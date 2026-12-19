package org.example.app.delivery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Keeps everything in memory. Data is lost on restart; complete consents are queued again at the next start. */
public class InMemoryDeliveryStore implements DeliveryStore {
    private final Map<String, DeliveryRecord> byKey = new LinkedHashMap<>();

    private static String key(String consentId, String target) { return target + "|" + consentId; }

    @Override public synchronized DeliveryRecord putIfAbsent(DeliveryRecord r) {
        return byKey.computeIfAbsent(key(r.getConsentId(), r.getTarget()), k -> r);
    }
    @Override public void save(DeliveryRecord r) { /* the record is the stored object */ }

    @Override public synchronized Optional<DeliveryRecord> find(String consentId, String target) {
        return Optional.ofNullable(byKey.get(key(consentId, target)));
    }
    @Override public synchronized List<DeliveryRecord> findAll() { return new ArrayList<>(byKey.values()); }
}
