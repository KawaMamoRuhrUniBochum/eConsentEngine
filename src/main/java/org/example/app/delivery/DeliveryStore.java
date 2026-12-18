package org.example.app.delivery;

import java.util.List;
import java.util.Optional;

public interface DeliveryStore {
    /** Returns the existing record, or stores and returns the new one. */
    DeliveryRecord putIfAbsent(DeliveryRecord record);
    Optional<DeliveryRecord> find(String consentId, String target);
    /** Oldest first. */
    List<DeliveryRecord> findAll();
}
