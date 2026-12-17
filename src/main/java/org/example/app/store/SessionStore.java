package org.example.app.store;

import org.example.app.domain.ConsentSession;

import java.util.Optional;

public interface SessionStore {
    void save(ConsentSession session);
    Optional<ConsentSession> find(String id);

    java.util.List<ConsentSession> findAll();
}
