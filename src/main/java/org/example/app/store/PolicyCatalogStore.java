package org.example.app.store;

import org.example.app.domain.PolicyValidity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The admin's default validity per policy code. */
public interface PolicyCatalogStore {

    record Entry(PolicyValidity validity, Instant updatedAt) { }

    void save(Entry entry);
    Optional<Entry> find(String normalizedCode);
    /** Sorted by code. */
    List<Entry> findAll();
    boolean delete(String normalizedCode);
}
