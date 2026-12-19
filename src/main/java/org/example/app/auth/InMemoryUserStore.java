package org.example.app.auth;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class InMemoryUserStore implements UserStore {
    private final Map<String, AppUser> byId = new LinkedHashMap<>();

    @Override
    public synchronized void save(AppUser u) {
        for (AppUser o : byId.values()) {
            if (!o.id().equals(u.id()) && o.username().equalsIgnoreCase(u.username())) {
                throw new AuthException(AuthException.Kind.CONFLICT, "The user name is already taken: " + u.username());
            }
        }
        byId.put(u.id(), u);
    }

    @Override
    public synchronized Optional<AppUser> findById(String id) { return Optional.ofNullable(byId.get(id)); }

    @Override
    public synchronized Optional<AppUser> findByUsername(String username) {
        String n = username == null ? "" : username.toLowerCase(Locale.ROOT);
        return byId.values().stream().filter(u -> u.username().toLowerCase(Locale.ROOT).equals(n)).findFirst();
    }

    @Override
    public synchronized List<AppUser> findAll() {
        List<AppUser> l = new ArrayList<>(byId.values());
        l.sort(Comparator.comparing(u -> u.username().toLowerCase(Locale.ROOT)));
        return l;
    }
}
