package org.example.app.auth;

import java.util.List;
import java.util.Optional;

public interface UserStore {
    /** Inserts or updates (by id). Throws {@link AuthException} (CONFLICT) when the user name belongs to another user. */
    void save(AppUser user);
    Optional<AppUser> findById(String id);
    /** The user name is compared without regard to upper and lower case. */
    Optional<AppUser> findByUsername(String username);
    /** Sorted by user name. */
    List<AppUser> findAll();
}
