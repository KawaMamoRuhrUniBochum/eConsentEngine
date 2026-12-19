package org.example.app.delivery;

import org.example.app.store.jdbc.Db;

import java.util.List;
import java.util.Optional;

/** The delivery queue in PostgreSQL: it survives a restart, so nothing that was not yet delivered is forgotten. */
public class JdbcDeliveryStore implements DeliveryStore {
    static final String SQL_INSERT = "INSERT INTO delivery_record (consent_id, target, status, attempts, last_error, last_attempt_at, next_attempt_at, sent_at, remote_ref, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (consent_id, target) DO NOTHING";
    static final String SQL_UPDATE = "UPDATE delivery_record SET status = ?, attempts = ?, last_error = ?, last_attempt_at = ?, next_attempt_at = ?, sent_at = ?, remote_ref = ? WHERE consent_id = ? AND target = ?";
    static final String SQL_FIND = "SELECT * FROM delivery_record WHERE consent_id = ? AND target = ?";
    static final String SQL_ALL = "SELECT * FROM delivery_record ORDER BY created_at, consent_id";

    private final Db db;

    public JdbcDeliveryStore(Db db) { this.db = db; }

    @Override
    public DeliveryRecord putIfAbsent(DeliveryRecord r) {
        db.update(SQL_INSERT, ps -> {
            ps.setString(1, r.getConsentId());
            ps.setString(2, r.getTarget());
            ps.setString(3, r.getStatus().name());
            ps.setInt(4, r.getAttempts());
            ps.setString(5, r.getLastError());
            Db.setTs(ps, 6, r.getLastAttemptAt());
            Db.setTs(ps, 7, r.getNextAttemptAt());
            Db.setTs(ps, 8, r.getSentAt());
            ps.setString(9, r.getRemoteRef());
            Db.setTs(ps, 10, r.getCreatedAt());
        });
        return find(r.getConsentId(), r.getTarget()).orElse(r);
    }

    @Override
    public void save(DeliveryRecord r) {
        db.update(SQL_UPDATE, ps -> {
            ps.setString(1, r.getStatus().name());
            ps.setInt(2, r.getAttempts());
            ps.setString(3, r.getLastError());
            Db.setTs(ps, 4, r.getLastAttemptAt());
            Db.setTs(ps, 5, r.getNextAttemptAt());
            Db.setTs(ps, 6, r.getSentAt());
            ps.setString(7, r.getRemoteRef());
            ps.setString(8, r.getConsentId());
            ps.setString(9, r.getTarget());
        });
    }

    @Override
    public Optional<DeliveryRecord> find(String consentId, String target) {
        return db.queryOne(SQL_FIND, ps -> { ps.setString(1, consentId); ps.setString(2, target); }, this::map);
    }

    @Override
    public List<DeliveryRecord> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    private DeliveryRecord map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return DeliveryRecord.restore(rs.getString("consent_id"), rs.getString("target"), DeliveryStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"), rs.getString("last_error"), Db.instant(rs, "last_attempt_at"), Db.instant(rs, "next_attempt_at"),
                Db.instant(rs, "sent_at"), rs.getString("remote_ref"), Db.instant(rs, "created_at"));
    }
}
