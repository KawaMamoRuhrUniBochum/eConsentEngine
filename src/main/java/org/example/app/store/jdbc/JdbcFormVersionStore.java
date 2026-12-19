package org.example.app.store.jdbc;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.domain.PolicyValidity;
import org.example.app.store.FormVersionStore;

import java.util.List;
import java.util.Optional;

/** Form versions in PostgreSQL. save() inserts or updates (status and validity of a version can change). */
public class JdbcFormVersionStore implements FormVersionStore {
    static final String SQL_UPSERT = "INSERT INTO form_version (id, template_key, template_json, profile_json, status, created_at, activated_at, created_from, validity) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb) ON CONFLICT (id) DO UPDATE SET status = EXCLUDED.status, activated_at = EXCLUDED.activated_at, created_from = EXCLUDED.created_from, validity = EXCLUDED.validity";
    static final String SQL_FIND = "SELECT * FROM form_version WHERE id = ?";
    static final String SQL_ALL = "SELECT * FROM form_version ORDER BY created_at, id";
    static final String SQL_DELETE = "DELETE FROM form_version WHERE id = ? AND status = 'DRAFT'";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Db db;

    public JdbcFormVersionStore(Db db) { this.db = db; }

    @Override
    public void save(FormVersion v) {
        String validity;
        try { validity = JSON.writeValueAsString(v.getValidity()); }
        catch (Exception e) { throw new Db.StorageException("Validity cannot be written: " + e.getMessage(), e); }
        db.update(SQL_UPSERT, ps -> {
            ps.setString(1, v.getId());
            ps.setString(2, v.getTemplateKey());
            ps.setString(3, v.getTemplateJson());
            ps.setString(4, v.getProfileJson());
            ps.setString(5, v.getStatus().name());
            Db.setTs(ps, 6, v.getCreatedAt());
            Db.setTs(ps, 7, v.getActivatedAt());
            ps.setString(8, v.getCreatedFrom());
            ps.setString(9, validity);
        });
    }

    @Override
    public Optional<FormVersion> find(String id) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, id), this::map); }

    @Override
    public List<FormVersion> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    @Override
    public void delete(String id) { db.update(SQL_DELETE, ps -> ps.setString(1, id)); }

    private FormVersion map(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<PolicyValidity> validity;
        try { validity = JSON.readValue(rs.getString("validity"), new TypeReference<List<PolicyValidity>>() { }); }
        catch (Exception e) { throw new Db.StorageException("Validity of form version " + rs.getString("id") + " cannot be read: " + e.getMessage(), e); }
        return FormVersion.restore(rs.getString("id"), rs.getString("template_key"), rs.getString("template_json"),
                rs.getString("profile_json"), FormVersionStatus.valueOf(rs.getString("status")), Db.instant(rs, "created_at"),
                Db.instant(rs, "activated_at"), rs.getString("created_from"), validity);
    }
}
