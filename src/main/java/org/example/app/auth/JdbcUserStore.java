package org.example.app.auth;

import org.example.app.store.jdbc.Db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public class JdbcUserStore implements UserStore {
    static final String SQL_UPSERT = "INSERT INTO app_user (id, username, display_name, password_hash, roles, enabled, must_change_password, failed_logins, locked_until, created_at, last_login_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET username = EXCLUDED.username, display_name = EXCLUDED.display_name, "
            + "password_hash = EXCLUDED.password_hash, roles = EXCLUDED.roles, enabled = EXCLUDED.enabled, must_change_password = EXCLUDED.must_change_password, "
            + "failed_logins = EXCLUDED.failed_logins, locked_until = EXCLUDED.locked_until, last_login_at = EXCLUDED.last_login_at";
    static final String SQL_BY_ID = "SELECT * FROM app_user WHERE id = ?";
    static final String SQL_BY_NAME = "SELECT * FROM app_user WHERE lower(username) = lower(?)";
    static final String SQL_ALL = "SELECT * FROM app_user ORDER BY lower(username)";

    private final Db db;

    public JdbcUserStore(Db db) { this.db = db; }

    @Override
    public void save(AppUser u) {
        try {
            db.update(SQL_UPSERT, ps -> {
                ps.setString(1, u.id());
                ps.setString(2, u.username());
                ps.setString(3, u.displayName());
                ps.setString(4, u.passwordHash());
                ps.setString(5, rolesToText(u.roles()));
                ps.setBoolean(6, u.enabled());
                ps.setBoolean(7, u.mustChangePassword());
                ps.setInt(8, u.failedLogins());
                Db.setTs(ps, 9, u.lockedUntil());
                Db.setTs(ps, 10, u.createdAt());
                Db.setTs(ps, 11, u.lastLoginAt());
            });
        } catch (Db.StorageException e) {
            if (e.getCause() instanceof SQLException s && "23505".equals(s.getSQLState())) {
                throw new AuthException(AuthException.Kind.CONFLICT, "The user name is already taken: " + u.username());
            }
            throw e;
        }
    }

    @Override public Optional<AppUser> findById(String id) { return db.queryOne(SQL_BY_ID, ps -> ps.setString(1, id), JdbcUserStore::map); }

    @Override public Optional<AppUser> findByUsername(String name) { return db.queryOne(SQL_BY_NAME, ps -> ps.setString(1, name == null ? "" : name), JdbcUserStore::map); }

    @Override public List<AppUser> findAll() { return db.query(SQL_ALL, Db.NONE, JdbcUserStore::map); }

    static String rolesToText(Set<Role> roles) {
        return roles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(","));
    }

    static Set<Role> rolesFromText(String text) {
        Set<Role> r = EnumSet.noneOf(Role.class);
        if (text != null) for (String p : text.split(",")) if (!p.isBlank()) r.add(Role.valueOf(p.trim()));
        return r;
    }

    private static AppUser map(ResultSet rs) throws SQLException {
        return new AppUser(rs.getString("id"), rs.getString("username"), rs.getString("display_name"), rs.getString("password_hash"),
                rolesFromText(rs.getString("roles")), rs.getBoolean("enabled"), rs.getBoolean("must_change_password"), rs.getInt("failed_logins"),
                Db.instant(rs, "locked_until"), Db.instant(rs, "created_at"), Db.instant(rs, "last_login_at"));
    }
}
