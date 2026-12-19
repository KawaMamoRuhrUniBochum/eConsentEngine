package org.example.app.auth;

import org.example.app.store.jdbc.Db;

import java.time.Instant;
import java.util.Optional;

public class JdbcAuthSessionStore implements AuthSessionStore {
    static final String SQL_UPSERT = "INSERT INTO auth_session (token_hash, user_id, csrf_token, created_at, expires_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?) "
            + "ON CONFLICT (token_hash) DO UPDATE SET last_seen_at = EXCLUDED.last_seen_at";
    static final String SQL_FIND = "SELECT * FROM auth_session WHERE token_hash = ?";
    static final String SQL_TOUCH = "UPDATE auth_session SET last_seen_at = ? WHERE token_hash = ?";
    static final String SQL_DELETE = "DELETE FROM auth_session WHERE token_hash = ?";
    static final String SQL_DELETE_USER = "DELETE FROM auth_session WHERE user_id = ?";
    static final String SQL_DELETE_EXPIRED = "DELETE FROM auth_session WHERE expires_at <= ?";

    private final Db db;

    public JdbcAuthSessionStore(Db db) { this.db = db; }

    @Override
    public void save(AuthSession s) {
        db.update(SQL_UPSERT, ps -> {
            ps.setString(1, s.tokenHash());
            ps.setString(2, s.userId());
            ps.setString(3, s.csrfToken());
            Db.setTs(ps, 4, s.createdAt());
            Db.setTs(ps, 5, s.expiresAt());
            Db.setTs(ps, 6, s.lastSeenAt());
        });
    }

    @Override
    public Optional<AuthSession> find(String hash) {
        return db.queryOne(SQL_FIND, ps -> ps.setString(1, hash), rs -> new AuthSession(rs.getString("token_hash"), rs.getString("user_id"),
                rs.getString("csrf_token"), Db.instant(rs, "created_at"), Db.instant(rs, "expires_at"), Db.instant(rs, "last_seen_at")));
    }

    @Override public void touch(String hash, Instant at) { db.update(SQL_TOUCH, ps -> { Db.setTs(ps, 1, at); ps.setString(2, hash); }); }
    @Override public void delete(String hash) { db.update(SQL_DELETE, ps -> ps.setString(1, hash)); }
    @Override public int deleteByUser(String userId) { return db.update(SQL_DELETE_USER, ps -> ps.setString(1, userId)); }
    @Override public int deleteExpired(Instant now) { return db.update(SQL_DELETE_EXPIRED, ps -> Db.setTs(ps, 1, now)); }
}
