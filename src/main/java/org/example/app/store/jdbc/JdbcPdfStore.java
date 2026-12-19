package org.example.app.store.jdbc;

import org.example.app.domain.ConsentPdf;
import org.example.app.store.PdfStore;

import java.util.Optional;

/** PDFs in PostgreSQL. Write once (the table also refuses UPDATE and DELETE by a trigger). */
public class JdbcPdfStore implements PdfStore {
    static final String SQL_INSERT = "INSERT INTO consent_pdf (consent_id, bytes, sha256, sealed, seal_description, created_at) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (consent_id) DO NOTHING";
    static final String SQL_BY_CONSENT = "SELECT * FROM consent_pdf WHERE consent_id = ?";
    static final String SQL_BY_HASH = "SELECT * FROM consent_pdf WHERE lower(sha256) = lower(?) ORDER BY created_at LIMIT 1";

    private final Db db;

    public JdbcPdfStore(Db db) { this.db = db; }

    @Override
    public ConsentPdf saveIfAbsent(ConsentPdf pdf) {
        db.update(SQL_INSERT, ps -> {
            ps.setString(1, pdf.getConsentId());
            ps.setBytes(2, pdf.getBytes());
            ps.setString(3, pdf.getSha256());
            ps.setBoolean(4, pdf.isSealed());
            ps.setString(5, pdf.getSealDescription());
            Db.setTs(ps, 6, pdf.getCreatedAt());
        });
        return findByConsent(pdf.getConsentId()).orElse(pdf);
    }

    @Override
    public Optional<ConsentPdf> findByConsent(String consentId) { return db.queryOne(SQL_BY_CONSENT, ps -> ps.setString(1, consentId), this::map); }

    @Override
    public Optional<ConsentPdf> findBySha256(String sha256) { return db.queryOne(SQL_BY_HASH, ps -> ps.setString(1, sha256), this::map); }

    private ConsentPdf map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ConsentPdf(rs.getString("consent_id"), rs.getBytes("bytes"), rs.getString("sha256"), rs.getBoolean("sealed"),
                rs.getString("seal_description"), Db.instant(rs, "created_at"));
    }
}
