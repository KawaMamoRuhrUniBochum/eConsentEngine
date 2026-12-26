package org.example.app.store.jdbc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.app.domain.FormVersion;
import org.example.app.domain.SignerRole;
import org.example.app.domain.FormVersionStatus;
import org.example.app.domain.PolicyValidity;
import org.example.app.store.FormVersionStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Form versions in PostgreSQL. save() inserts or updates (status and validity of a version can change). */
public class JdbcFormVersionStore implements FormVersionStore {
    static final String SQL_UPSERT = "INSERT INTO form_version (id, template_key, template_json, profile_json, status, created_at, activated_at, created_from, validity, min_age_years, max_age_years, signer_role, placeholder_confirmation) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET status = EXCLUDED.status, activated_at = EXCLUDED.activated_at, created_from = EXCLUDED.created_from, validity = EXCLUDED.validity, min_age_years = EXCLUDED.min_age_years, max_age_years = EXCLUDED.max_age_years, signer_role = EXCLUDED.signer_role, placeholder_confirmation = EXCLUDED.placeholder_confirmation";
    static final String SQL_FIND = "SELECT * FROM form_version WHERE id = ?";
    static final String SQL_ALL = "SELECT * FROM form_version ORDER BY created_at, id";
    static final String SQL_DELETE = "DELETE FROM form_version WHERE id = ? AND status = 'DRAFT'";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Db db;

    public JdbcFormVersionStore(Db db) { this.db = db; }

    @Override
    public void save(FormVersion v) {
        String validity = validityJson(v.getValidity());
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
            if (v.getMinAgeYears() == null) ps.setNull(10, java.sql.Types.INTEGER); else ps.setInt(10, v.getMinAgeYears());
            if (v.getMaxAgeYears() == null) ps.setNull(11, java.sql.Types.INTEGER); else ps.setInt(11, v.getMaxAgeYears());
            ps.setString(12, v.getSignerRole().name());
            ps.setString(13, PlaceholderJson.write(v.getPlaceholderConfirmation()));
        });
    }

    @Override
    public Optional<FormVersion> find(String id) { return db.queryOne(SQL_FIND, ps -> ps.setString(1, id), this::map); }

    @Override
    public List<FormVersion> findAll() { return db.query(SQL_ALL, Db.NONE, this::map); }

    @Override
    public void delete(String id) { db.update(SQL_DELETE, ps -> ps.setString(1, id)); }

    /** Written field by field, not by bean introspection (PolicyValidity has helper methods such as isComplete() that are not data). */
    static String validityJson(List<PolicyValidity> list) {
        ArrayNode a = JSON.createArrayNode();
        for (PolicyValidity p : list) {
            ObjectNode o = a.addObject();
            o.put("code", p.code());
            o.put("display", p.display());
            if (p.durationYears() == null) o.putNull("durationYears"); else o.put("durationYears", p.durationYears());
            if (p.inclusiveEndDay() == null) o.putNull("inclusiveEndDay"); else o.put("inclusiveEndDay", p.inclusiveEndDay());
            ArrayNode modules = o.putArray("modules");
            p.modules().forEach(modules::add);
            o.put("source", p.source());
        }
        return a.toString();
    }

    /** Reads only the known fields; anything else in the JSON is ignored. */
    static List<PolicyValidity> validityOf(String json) throws java.io.IOException {
        List<PolicyValidity> out = new ArrayList<>();
        for (JsonNode o : JSON.readTree(json)) {
            List<String> modules = new ArrayList<>();
            o.path("modules").forEach(m -> modules.add(m.asText()));
            out.add(new PolicyValidity(text(o, "code"), text(o, "display"),
                    o.hasNonNull("durationYears") ? o.get("durationYears").asInt() : null,
                    o.hasNonNull("inclusiveEndDay") ? o.get("inclusiveEndDay").asBoolean() : null,
                    modules, text(o, "source")));
        }
        return out;
    }

    private static String text(JsonNode o, String field) { return o.hasNonNull(field) ? o.get(field).asText() : null; }

    private FormVersion map(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<PolicyValidity> validity;
        try { validity = validityOf(rs.getString("validity")); }
        catch (java.io.IOException e) { throw new Db.StorageException("Validity of form version " + rs.getString("id") + " cannot be read: " + e.getMessage(), e); }
        FormVersion v = FormVersion.restore(rs.getString("id"), rs.getString("template_key"), rs.getString("template_json"),
                rs.getString("profile_json"), FormVersionStatus.valueOf(rs.getString("status")), Db.instant(rs, "created_at"),
                Db.instant(rs, "activated_at"), rs.getString("created_from"), validity);
        int min = rs.getInt("min_age_years"), max;
        Integer minAge = rs.wasNull() ? null : min;
        max = rs.getInt("max_age_years");
        v.setAgeRange(minAge, rs.wasNull() ? null : max);
        v.setSignerRole(SignerRole.of(rs.getString("signer_role")));
        v.setPlaceholderConfirmation(PlaceholderJson.read(rs.getString("placeholder_confirmation")));
        return v;
    }
}
