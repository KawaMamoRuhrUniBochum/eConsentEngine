package org.example.app.store.jdbc;

import org.example.app.store.WithdrawalTemplateStore;

import java.util.List;
import java.util.Optional;

public class JdbcWithdrawalTemplateStore implements WithdrawalTemplateStore {
    static final String SQL_UPSERT = "INSERT INTO gics_withdrawal_template (slot, template_key, json, sha256, uploaded_at, placeholder_confirmation) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (slot) DO UPDATE SET template_key = EXCLUDED.template_key, json = EXCLUDED.json, sha256 = EXCLUDED.sha256, uploaded_at = EXCLUDED.uploaded_at, placeholder_confirmation = EXCLUDED.placeholder_confirmation";
    static final String SQL_FIND = "SELECT * FROM gics_withdrawal_template WHERE slot = ?";
    static final String SQL_ALL = "SELECT * FROM gics_withdrawal_template ORDER BY slot";
    static final String SQL_DELETE = "DELETE FROM gics_withdrawal_template WHERE slot = ?";

    private final Db db;

    public JdbcWithdrawalTemplateStore(Db db) { this.db = db; }

    @Override
    public void save(Stored t) {
        db.update(SQL_UPSERT, ps -> {
            ps.setString(1, t.slot());
            ps.setString(2, t.templateKey());
            ps.setString(3, t.json());
            ps.setString(4, t.sha256());
            Db.setTs(ps, 5, t.uploadedAt());
            ps.setString(6, PlaceholderJson.write(t.confirmation()));
        });
    }

    @Override public Optional<Stored> find(String slot) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, slot), this::map); }
    @Override public List<Stored> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }
    @Override public boolean delete(String slot) { return db.update(SQL_DELETE, ps -> ps.setString(1, slot)) > 0; }

    private Stored map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Stored(rs.getString("slot"), rs.getString("template_key"), rs.getString("json"), rs.getString("sha256"), Db.instant(rs, "uploaded_at"),
                PlaceholderJson.read(rs.getString("placeholder_confirmation")));
    }
}
