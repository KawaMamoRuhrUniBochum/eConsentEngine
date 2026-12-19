package org.example.app.auth;

import java.util.Set;

/** Who is making the request that is being handled right now (set by the filter, cleared at its end). */
public final class CurrentUser {
    /** The signed-in person, or a stand-in when the login is switched off. */
    public record Principal(String userId, String username, String displayName, Set<Role> roles, String csrfToken,
                            boolean mustChangePassword, String mode) {
        public boolean has(Role r) { return roles.contains(r); }
    }

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private CurrentUser() { }

    public static void set(Principal p) { CURRENT.set(p); }
    public static void clear() { CURRENT.remove(); }
    public static Principal get() { return CURRENT.get(); }

    /** For the audit log: the user name, "tablet" is used by the caller for requests without a login. */
    public static String name() { Principal p = CURRENT.get(); return p == null ? null : p.username(); }
}
