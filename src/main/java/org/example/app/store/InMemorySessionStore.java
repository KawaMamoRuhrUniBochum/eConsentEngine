package org.example.app.store;

import org.example.app.domain.ConsentSession;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps everything in memory. Data is lost on restart. */
public class InMemorySessionStore implements SessionStore {

    private final Map<String, ConsentSession> byId = new ConcurrentHashMap<>();

    @Override
    public void save(ConsentSession session) { byId.put(session.getId(), session); }

    @Override
    public Optional<ConsentSession> find(String id) { return Optional.ofNullable(byId.get(id)); }
}
