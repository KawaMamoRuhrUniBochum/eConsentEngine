package org.example.app.store.jdbc;

import org.example.app.domain.ConsentSession;
import org.example.app.domain.SessionStatus;
import org.example.app.store.SessionStore;

import java.util.List;
import java.util.Optional;

/** Sessions in PostgreSQL. save() inserts or updates the status. */
public class JdbcSessionStore implements SessionStore {
    static final String SQL_UPSERT = "INSERT INTO consent_session (id, form_version_id, patient_ref, organization_ref, patient_name, institution_name, created_at, expires_at, status, revokes_consent_id, patient_birth_date, guardian_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET status = EXCLUDED.status";
    static final String SQL_FIND = "SELECT * FROM consent_session WHERE id = ?";
    static final String SQL_ALL = "SELECT * FROM consent_session ORDER BY created_at, id";

    private final Db db;

    public JdbcSessionStore(Db db) { this.db = db; }

    @Override
    public void save(ConsentSession s) {
        db.update(SQL_UPSERT, ps -> {
            ps.setString(1, s.getId());
            ps.setString(2, s.getFormVersionId());
            ps.setString(3, s.getPatientRef());
            ps.setString(4, s.getOrganizationRef());
            ps.setString(5, s.getPatientName());
            ps.setString(6, s.getInstitutionName());
            Db.setTs(ps, 7, s.getCreatedAt());
            Db.setTs(ps, 8, s.getExpiresAt());
            ps.setString(9, s.getStatus().name());
            ps.setString(10, s.getRevokesConsentId());
            if (s.getPatientBirthDate() == null) ps.setNull(11, java.sql.Types.DATE); else ps.setDate(11, java.sql.Date.valueOf(s.getPatientBirthDate()));
            if (s.getGuardianCount() == null) ps.setNull(12, java.sql.Types.INTEGER); else ps.setInt(12, s.getGuardianCount());
        });
    }

    @Override
    public Optional<ConsentSession> find(String id) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, id), this::map); }

    @Override
    public List<ConsentSession> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    private ConsentSession map(java.sql.ResultSet rs) throws java.sql.SQLException {
        int gc = rs.getInt("guardian_count");
        Integer guardianCount = rs.wasNull() ? null : gc;
        ConsentSession s = new ConsentSession(rs.getString("id"), rs.getString("form_version_id"), rs.getString("patient_ref"),
                rs.getString("organization_ref"), rs.getString("patient_name"), rs.getString("institution_name"),
                Db.instant(rs, "created_at"), Db.instant(rs, "expires_at"), rs.getString("revokes_consent_id"),
                rs.getDate("patient_birth_date") == null ? null : rs.getDate("patient_birth_date").toLocalDate(), guardianCount);
        s.setStatus(SessionStatus.valueOf(rs.getString("status")));
        return s;
    }
}
