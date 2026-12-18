package org.example.app.store;

import org.example.app.domain.FormVersion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Keeps everything in memory. Data is lost on restart. */
public class InMemoryFormVersionStore implements FormVersionStore {

    private final Map<String, FormVersion> byId = new LinkedHashMap<>();

    @Override
    public synchronized void save(FormVersion version) { byId.put(version.getId(), version); }

    @Override
    public synchronized Optional<FormVersion> find(String id) { return Optional.ofNullable(byId.get(id)); }

    @Override
    public synchronized void delete(String id) { byId.remove(id); }

    @Override
    public synchronized List<FormVersion> findAll() { return new ArrayList<>(byId.values()); }
}
