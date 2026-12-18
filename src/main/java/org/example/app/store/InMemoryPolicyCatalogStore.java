package org.example.app.store;

import org.example.consent.populator.PolicyPeriodRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/** Keeps the catalog in memory. Data is lost on restart (it is seeded again from policy-validity-rules.json). */
public class InMemoryPolicyCatalogStore implements PolicyCatalogStore {

    private final TreeMap<String, Entry> byCode = new TreeMap<>();

    @Override
    public synchronized void save(Entry entry) {
        byCode.put(PolicyPeriodRegistry.normalize(entry.validity().code()), entry);
    }

    @Override
    public synchronized Optional<Entry> find(String code) { return Optional.ofNullable(byCode.get(code)); }

    @Override
    public synchronized List<Entry> findAll() { return new ArrayList<>(byCode.values()); }

    @Override
    public synchronized boolean delete(String code) { return byCode.remove(code) != null; }
}
