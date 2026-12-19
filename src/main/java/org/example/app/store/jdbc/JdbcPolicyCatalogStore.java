package org.example.app.store.jdbc;

import org.example.app.domain.PolicyValidity;
import org.example.app.store.PolicyCatalogStore;
import org.example.consent.populator.PolicyPeriodRegistry;

import java.util.List;
import java.util.Optional;

/** The admin's validity catalog in PostgreSQL, keyed by the normalized policy code. */
public class JdbcPolicyCatalogStore implements PolicyCatalogStore {
    static final String SQL_UPSERT = "INSERT INTO policy_catalog (code, display, duration_years, inclusive_end_day, source, updated_at) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (code) DO UPDATE SET display = EXCLUDED.display, duration_years = EXCLUDED.duration_years, inclusive_end_day = EXCLUDED.inclusive_end_day, source = EXCLUDED.source, updated_at = EXCLUDED.updated_at";
    static final String SQL_FIND = "SELECT * FROM policy_catalog WHERE code = ?";
    static final String SQL_ALL = "SELECT * FROM policy_catalog ORDER BY code";
    static final String SQL_DELETE = "DELETE FROM policy_catalog WHERE code = ?";

    private final Db db;

    public JdbcPolicyCatalogStore(Db db) { this.db = db; }

    @Override
    public void save(Entry e) {
        PolicyValidity v = e.validity();
        db.update(SQL_UPSERT, ps -> {
            ps.setString(1, PolicyPeriodRegistry.normalize(v.code()));
            ps.setString(2, v.display());
            Db.setInt(ps, 3, v.durationYears());
            Db.setBool(ps, 4, v.inclusiveEndDay());
            ps.setString(5, v.source());
            Db.setTs(ps, 6, e.updatedAt());
        });
    }

    @Override
    public Optional<Entry> find(String code) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, code), this::map); }

    @Override
    public List<Entry> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    @Override
    public boolean delete(String code) { return db.update(SQL_DELETE, ps -> ps.setString(1, code)) > 0; }

    private Entry map(java.sql.ResultSet rs) throws java.sql.SQLException {
        PolicyValidity v = new PolicyValidity(rs.getString("code"), rs.getString("display"), Db.getInt(rs, "duration_years"),
                Db.getBool(rs, "inclusive_end_day"), List.of(), rs.getString("source"));
        return new Entry(v, Db.instant(rs, "updated_at"));
    }
}
