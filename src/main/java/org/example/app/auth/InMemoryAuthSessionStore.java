package org.example.app.auth;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class InMemoryAuthSessionStore implements AuthSessionStore {
    private final Map<String, AuthSession> byHash = new HashMap<>();

    @Override public synchronized void save(AuthSession s) { byHash.put(s.tokenHash(), s); }

    @Override public synchronized Optional<AuthSession> find(String tokenHash) { return Optional.ofNullable(byHash.get(tokenHash)); }

    @Override
    public synchronized void touch(String tokenHash, Instant lastSeenAt) {
        AuthSession s = byHash.get(tokenHash);
        if (s != null) byHash.put(tokenHash, new AuthSession(s.tokenHash(), s.userId(), s.csrfToken(), s.createdAt(), s.expiresAt(), lastSeenAt));
    }

    @Override public synchronized void delete(String tokenHash) { byHash.remove(tokenHash); }

    @Override
    public synchronized int deleteByUser(String userId) {
        int before = byHash.size();
        byHash.values().removeIf(s -> s.userId().equals(userId));
        return before - byHash.size();
    }

    @Override
    public synchronized int deleteExpired(Instant now) {
        int before = byHash.size();
        byHash.values().removeIf(s -> !now.isBefore(s.expiresAt()));
        return before - byHash.size();
    }
}
