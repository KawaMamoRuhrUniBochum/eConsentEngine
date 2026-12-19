package org.example.app.web;

import org.example.app.auth.AppUser;
import org.example.app.auth.AuditEntry;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }

    public record LoginRequest(String username, String password) { }
    public record PasswordChangeRequest(String oldPassword, String newPassword) { }
    /** What the browser needs before login: the mode and, for oidc, where to log in. */
    public record AuthConfigDto(String mode, OidcDto oidc) { }
    public record OidcDto(String authority, String clientId, String scope) { }
    public record MeDto(String username, String displayName, List<String> roles, String csrfToken, boolean mustChangePassword, String mode) { }

    public record CreateUserRequest(String username, String displayName, List<String> roles, String password, Boolean mustChangePassword) { }
    public record UpdateUserRequest(String displayName, List<String> roles, Boolean enabled) { }
    public record ResetPasswordRequest(String password) { }

    public record UserDto(String id, String username, String displayName, List<String> roles, boolean enabled, boolean mustChangePassword,
                          boolean locked, int failedLogins, Instant createdAt, Instant lastLoginAt) {
        public static UserDto of(AppUser u, Clock clock) {
            return new UserDto(u.id(), u.username(), u.displayName(), u.roles().stream().map(Enum::name).sorted().toList(), u.enabled(),
                    u.mustChangePassword(), u.isLockedAt(clock.instant()), u.failedLogins(), u.createdAt(), u.lastLoginAt());
        }
    }

    public record AuditPageDto(long total, int limit, int offset, List<AuditEntry> entries) { }
}
