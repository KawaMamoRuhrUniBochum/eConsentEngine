package org.example.app.store.jdbc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.app.domain.ConsentStatus;
import org.example.app.domain.Countersignature;
import org.example.app.domain.StoredConsent;
import org.example.app.store.ConsentStore;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SignaturePayload;
import org.example.consent.submission.TabletSubmission;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Consents in PostgreSQL. The submission (answers and the patient's signature) is kept as JSON exactly as it arrived.
 * The two "only once" rules are enforced by the database: the UNIQUE session id and the update that only fills an empty
 * countersignature, so they hold even when several requests arrive at the same time.
 */
public class JdbcConsentStore implements ConsentStore {
    static final String SQL_INSERT = "INSERT INTO stored_consent (id, session_id, form_version_id, idempotency_key, status, consent_json, text_hash, messages, submission, signed_at, created_at, narrative_html) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?) ON CONFLICT (session_id) DO NOTHING";
    static final String SQL_FIND = "SELECT * FROM stored_consent WHERE id = ?";
    static final String SQL_BY_SESSION = "SELECT * FROM stored_consent WHERE session_id = ?";
    static final String SQL_ALL = "SELECT * FROM stored_consent ORDER BY created_at, id";
    static final String SQL_COUNTERSIGN = "UPDATE stored_consent SET cs_idempotency_key = ?, cs_signer_name = ?, cs_function = ?, cs_format = ?, cs_image = ?, cs_signed_at = ?, cs_created_at = ? WHERE id = ? AND cs_created_at IS NULL";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Db db;

    public JdbcConsentStore(Db db) { this.db = db; }

    @Override
    public StoredConsent saveIfSessionHasNone(StoredConsent c) {
        String messages = messagesJson(c.getMessages());
        String submission = submissionJson(c.getSubmission());
        int inserted = db.update(SQL_INSERT, ps -> {
            ps.setString(1, c.getId());
            ps.setString(2, c.getSessionId());
            ps.setString(3, c.getFormVersionId());
            ps.setString(4, c.getIdempotencyKey());
            ps.setString(5, c.getStatus().name());
            ps.setString(6, c.getConsentJson());
            ps.setString(7, c.getTextHash());
            ps.setString(8, messages);
            ps.setString(9, submission);
            Db.setTs(ps, 10, c.getSignedAt());
            Db.setTs(ps, 11, c.getCreatedAt());
            ps.setString(12, c.getNarrativeHtml());
        });
        if (inserted == 1) {
            // a countersignature given with the consent (not the normal path) is added by the same rule as later ones
            if (c.getCountersignature() != null) return attachCountersignature(c.getId(), c.getCountersignature()).orElse(c);
            return c;
        }
        return findBySession(c.getSessionId()).orElseThrow(() -> new Db.StorageException("Consent of session " + c.getSessionId() + " vanished", null));
    }

    @Override
    public Optional<StoredConsent> attachCountersignature(String consentId, Countersignature cs) {
        db.update(SQL_COUNTERSIGN, ps -> {
            ps.setString(1, cs.getIdempotencyKey());
            ps.setString(2, cs.getSignerName());
            ps.setString(3, cs.getFunction());
            ps.setString(4, cs.getFormat());
            ps.setBytes(5, cs.getImageData());
            Db.setTs(ps, 6, cs.getSignedAt());
            Db.setTs(ps, 7, cs.getCreatedAt());
            ps.setString(8, consentId);
        });
        // 0 rows changed: another countersignature was there first (or the consent does not exist). Either way: read what is stored.
        return find(consentId);
    }

    @Override
    public Optional<StoredConsent> find(String id) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, id), this::map); }

    @Override
    public Optional<StoredConsent> findBySession(String sessionId) { return db.queryOne(SQL_BY_SESSION, ps -> ps.setString(1, sessionId), this::map); }

    @Override
    public List<StoredConsent> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    // ---- JSON of the submission ----

    static String messagesJson(List<String> messages) {
        ArrayNode a = JSON.createArrayNode();
        if (messages != null) messages.forEach(a::add);
        return a.toString();
    }

    static String submissionJson(TabletSubmission s) {
        ObjectNode o = JSON.createObjectNode();
        if (s != null) {
            o.put("idempotencyKey", s.getIdempotencyKey());
            ObjectNode answers = o.putObject("answers");
            s.getAnswers().forEach((k, a) -> answers.put(k, a == null ? null : a.name()));
            if (s.getSignedAt() != null) o.put("signedAt", s.getSignedAt().toString());
            SignaturePayload sig = s.getSignature();
            if (sig != null) {
                ObjectNode so = o.putObject("signature");
                so.put("signerName", sig.getSignerName());
                so.put("format", sig.getFormat());
                so.put("imageBase64", sig.getImageBase64());
                putDynamics(so, sig.getDynamics());
            }
            SignaturePayload second = s.getSecondSignature();
            if (second != null) {
                ObjectNode so = o.putObject("secondSignature");
                so.put("signerName", second.getSignerName());
                so.put("format", second.getFormat());
                so.put("imageBase64", second.getImageBase64());
                putDynamics(so, second.getDynamics());
            }
        }
        return o.toString();
    }

    static TabletSubmission submissionOf(String json) throws java.io.IOException {
        JsonNode o = JSON.readTree(json);
        TabletSubmission s = new TabletSubmission();
        s.setIdempotencyKey(text(o, "idempotencyKey"));
        java.util.LinkedHashMap<String, Answer> answers = new java.util.LinkedHashMap<>();
        o.path("answers").fields().forEachRemaining(e -> answers.put(e.getKey(), e.getValue().isNull() ? null : Answer.valueOf(e.getValue().asText())));
        s.setAnswers(answers);
        String at = text(o, "signedAt");
        if (at != null) s.setSignedAt(Instant.parse(at));
        if (o.hasNonNull("signature")) {
            JsonNode so = o.get("signature");
            SignaturePayload sig = new SignaturePayload();
            sig.setSignerName(text(so, "signerName"));
            sig.setFormat(text(so, "format"));
            sig.setImageBase64(text(so, "imageBase64"));
            sig.setDynamics(dynamicsOf(so.get("dynamics")));
            s.setSignature(sig);
        }
        if (o.hasNonNull("secondSignature")) {
            JsonNode so = o.get("secondSignature");
            SignaturePayload sig = new SignaturePayload();
            sig.setSignerName(text(so, "signerName"));
            sig.setFormat(text(so, "format"));
            sig.setImageBase64(text(so, "imageBase64"));
            sig.setDynamics(dynamicsOf(so.get("dynamics")));
            s.setSecondSignature(sig);
        }
        return s;
    }

    private static void putDynamics(ObjectNode so, org.example.consent.submission.SignatureDynamics d) {
        if (d == null) return;
        ObjectNode o = so.putObject("dynamics");
        o.put("source", d.getSource());
        o.put("pointerType", d.getPointerType());
        o.put("strokeCount", d.getStrokeCount());
        o.put("pointCount", d.getPointCount());
        o.put("durationMs", d.getDurationMs());
        o.put("pressureAvailable", d.isPressureAvailable());
        if (d.getPressureMean() != null) o.put("pressureMean", d.getPressureMean());
        if (d.getPressureMax() != null) o.put("pressureMax", d.getPressureMax());
        o.put("tiltAvailable", d.isTiltAvailable());
        o.put("twistAvailable", d.isTwistAvailable());
        o.put("contactSizeAvailable", d.isContactSizeAvailable());
        o.put("samplesPerSecond", d.getSamplesPerSecond());
        ObjectNode dev = o.putObject("device");
        d.getDevice().forEach(dev::put);
        ArrayNode strokes = o.putArray("strokes");
        for (java.util.List<double[]> s : d.getStrokes()) {
            ArrayNode a = strokes.addArray();
            for (double[] p : s) { ArrayNode pt = a.addArray(); for (double v : p) pt.add(v); }
        }
    }

    private static org.example.consent.submission.SignatureDynamics dynamicsOf(JsonNode o) {
        if (o == null || o.isNull()) return null;
        org.example.consent.submission.SignatureDynamics d = new org.example.consent.submission.SignatureDynamics();
        d.setSource(text(o, "source"));
        java.util.Map<String, String> dev = new java.util.LinkedHashMap<>();
        o.path("device").fields().forEachRemaining(e -> dev.put(e.getKey(), e.getValue().asText()));
        d.setDevice(dev);
        d.setPointerType(text(o, "pointerType"));
        java.util.List<java.util.List<double[]>> strokes = new java.util.ArrayList<>();
        for (JsonNode s : o.path("strokes")) {
            java.util.List<double[]> pts = new java.util.ArrayList<>();
            for (JsonNode p : s) {
                double[] v = new double[p.size()];
                for (int i = 0; i < v.length; i++) v[i] = p.get(i).asDouble();
                pts.add(v);
            }
            strokes.add(pts);
        }
        d.setStrokes(strokes);
        d.recompute();
        return d;
    }

    private static String text(JsonNode o, String field) { return o.hasNonNull(field) ? o.get(field).asText() : null; }

    private StoredConsent map(java.sql.ResultSet rs) throws java.sql.SQLException {
        String id = rs.getString("id");
        try {
            List<String> messages = new ArrayList<>();
            JSON.readTree(rs.getString("messages")).forEach(n -> messages.add(n.asText()));
            Countersignature cs = null;
            if (rs.getTimestamp("cs_created_at") != null) {
                cs = new Countersignature(rs.getString("cs_idempotency_key"), rs.getString("cs_signer_name"), rs.getString("cs_function"),
                        rs.getString("cs_format"), rs.getBytes("cs_image"), Db.instant(rs, "cs_signed_at"), Db.instant(rs, "cs_created_at"));
            }
            return new StoredConsent(id, rs.getString("session_id"), rs.getString("form_version_id"), rs.getString("idempotency_key"),
                    ConsentStatus.valueOf(rs.getString("status")), rs.getString("consent_json"), rs.getString("text_hash"), messages,
                    submissionOf(rs.getString("submission")), Db.instant(rs, "signed_at"), Db.instant(rs, "created_at"),
                    rs.getString("narrative_html"), cs);
        } catch (java.io.IOException e) {
            throw new Db.StorageException("The stored consent " + id + " cannot be read: " + e.getMessage(), e);
        }
    }
}
