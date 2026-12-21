package org.example.app.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

public class InMemoryWithdrawalTemplateStore implements WithdrawalTemplateStore {
    private final TreeMap<String, Stored> bySlot = new TreeMap<>();

    @Override public synchronized void save(Stored t) { bySlot.put(t.slot(), t); }
    @Override public synchronized Optional<Stored> find(String slot) { return Optional.ofNullable(bySlot.get(slot)); }
    @Override public synchronized List<Stored> findAll() { return new ArrayList<>(bySlot.values()); }
    @Override public synchronized boolean delete(String slot) { return bySlot.remove(slot) != null; }
}
