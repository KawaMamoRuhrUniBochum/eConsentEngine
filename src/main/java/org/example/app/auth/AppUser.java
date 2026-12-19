package org.example.app.auth;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

/** A person who may sign in. Immutable; every change makes a new object that is saved. */
public record AppUser(String id, String username, String displayName, String passwordHash, Set<Role> roles, boolean enabled,
                      boolean mustChangePassword, int failedLogins, Instant lockedUntil, Instant createdAt, Instant lastLoginAt) {

    public AppUser {
        roles = roles == null || roles.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(roles));
    }

    public boolean isLockedAt(Instant now) { return lockedUntil != null && now.isBefore(lockedUntil); }

    public boolean has(Role r) { return roles.contains(r); }

    public AppUser withPassword(String hash, boolean mustChange) {
        return new AppUser(id, username, displayName, hash, roles, enabled, mustChange, 0, null, createdAt, lastLoginAt);
    }

    public AppUser withProfile(String newDisplayName, Set<Role> newRoles, boolean newEnabled) {
        return new AppUser(id, username, newDisplayName, passwordHash, newRoles, newEnabled, mustChangePassword, failedLogins, lockedUntil, createdAt, lastLoginAt);
    }

    public AppUser withFailedLogin(int count, Instant lockedUntilValue) {
        return new AppUser(id, username, displayName, passwordHash, roles, enabled, mustChangePassword, count, lockedUntilValue, createdAt, lastLoginAt);
    }

    public AppUser withSuccessfulLogin(Instant now, String newHash) {
        return new AppUser(id, username, displayName, newHash != null ? newHash : passwordHash, roles, enabled, mustChangePassword, 0, null, createdAt, now);
    }

    public AppUser unlocked() { return withFailedLogin(0, null); }
}
