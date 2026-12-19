package org.example.app.auth;

import java.time.Instant;
import java.util.Optional;

public interface AuthSessionStore {
    void save(AuthSession session);
    Optional<AuthSession> find(String tokenHash);
    /** Writes the time of the last request. */
    void touch(String tokenHash, Instant lastSeenAt);
    void delete(String tokenHash);
    /** Signs the user out everywhere (password changed, user disabled). @return how many logins were removed */
    int deleteByUser(String userId);
    int deleteExpired(Instant now);
}
