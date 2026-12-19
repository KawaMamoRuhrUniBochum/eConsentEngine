package org.example.app.auth;

import org.example.app.store.jdbc.Db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class JdbcAuditStore implements AuditStore {
    static final String SQL_INSERT = "INSERT INTO audit_log (at, actor, roles, action, target_type, target_id, outcome, ip, detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
    static final String SQL_WHERE = " WHERE (?::timestamptz IS NULL OR at >= ?::timestamptz) AND (?::timestamptz IS NULL OR at <= ?::timestamptz)"
            + " AND (?::text IS NULL OR lower(actor) = lower(?::text)) AND (?::text IS NULL OR action LIKE ?::text)"
            + " AND (?::text IS NULL OR outcome = ?::text)";
    static final String SQL_FIND = "SELECT * FROM audit_log" + SQL_WHERE + " ORDER BY id DESC LIMIT ? OFFSET ?";
    static final String SQL_COUNT = "SELECT count(*) AS n FROM audit_log" + SQL_WHERE;

    private final Db db;

    public JdbcAuditStore(Db db) { this.db = db; }

    @Override
    public void append(AuditEntry e) {
        db.update(SQL_INSERT, ps -> {
            Db.setTs(ps, 1, e.at());
            ps.setString(2, e.actor());
            ps.setString(3, e.roles());
            ps.setString(4, e.action());
            ps.setString(5, e.targetType());
            ps.setString(6, e.targetId());
            ps.setString(7, e.outcome());
            ps.setString(8, e.ip());
            ps.setString(9, e.detail());
        });
    }

    @Override
    public List<AuditEntry> find(Query q) {
        return db.query(SQL_FIND, ps -> {
            bindWhere(ps, q);
            ps.setInt(11, Math.max(1, q.limit()));
            ps.setInt(12, Math.max(0, q.offset()));
        }, JdbcAuditStore::map);
    }

    @Override
    public long count(Query q) {
        return db.queryOne(SQL_COUNT, ps -> bindWhere(ps, q), rs -> rs.getLong("n")).orElse(0L);
    }

    private static void bindWhere(java.sql.PreparedStatement ps, Query q) throws SQLException {
        Db.setTs(ps, 1, q.from());
        Db.setTs(ps, 2, q.from());
        Db.setTs(ps, 3, q.to());
        Db.setTs(ps, 4, q.to());
        String actor = blank(q.actor());
        ps.setString(5, actor);
        ps.setString(6, actor);
        String like = likeOf(blank(q.action()));
        ps.setString(7, like);
        ps.setString(8, like);
        String outcome = blank(q.outcome());
        ps.setString(9, outcome);
        ps.setString(10, outcome);
    }

    static String likeOf(String action) {
        if (action == null) return null;
        String esc = action.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return action.endsWith("*") ? esc.substring(0, esc.length() - 1) + "%" : esc;
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static AuditEntry map(ResultSet rs) throws SQLException {
        return new AuditEntry(rs.getLong("id"), Db.instant(rs, "at"), rs.getString("actor"), rs.getString("roles"), rs.getString("action"),
                rs.getString("target_type"), rs.getString("target_id"), rs.getString("outcome"), rs.getString("ip"), rs.getString("detail"));
    }
}
