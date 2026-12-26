package org.example.app.store;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The uploaded gICS withdrawal templates, at most one per slot (PARTIAL, FULL). */
public interface WithdrawalTemplateStore {

    record Stored(String slot, String templateKey, String json, String sha256, Instant uploadedAt,
                  org.example.app.domain.PlaceholderConfirmation confirmation) {
        public Stored(String slot, String templateKey, String json, String sha256, Instant uploadedAt) {
            this(slot, templateKey, json, sha256, uploadedAt, null);
        }
    }

    /** Replaces what the slot held. */
    void save(Stored template);
    Optional<Stored> find(String slot);
    List<Stored> findAll();
    boolean delete(String slot);
}
