package org.example.app.store;

import org.example.app.delivery.DeliveryRecord;
import org.example.app.delivery.DeliveryStatus;
import org.example.app.delivery.JdbcDeliveryStore;
import org.example.app.domain.ConsentPdf;
import org.example.app.domain.ConsentSession;
import org.example.app.domain.ConsentStatus;
import org.example.app.domain.Countersignature;
import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.domain.PolicyValidity;
import org.example.app.domain.SessionStatus;
import org.example.app.domain.StoredConsent;
import org.example.app.domain.WorkflowState;
import org.example.app.store.jdbc.Db;
import org.example.app.store.jdbc.JdbcConsentStore;
import org.example.app.store.jdbc.JdbcFormVersionStore;
import org.example.app.store.jdbc.JdbcPdfStore;
import org.example.app.store.jdbc.JdbcPolicyCatalogStore;
import org.example.app.store.jdbc.JdbcSessionStore;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SignaturePayload;
import org.example.consent.submission.TabletSubmission;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the database stores against a real PostgreSQL. They run only when the environment variable
 * ECONSENT_TEST_DB_URL is set (for example jdbc:postgresql://localhost:5432/econsent) together with ECONSENT_TEST_DB_USER and
 * ECONSENT_TEST_DB_PASSWORD; otherwise they are skipped. Every run works in its own new schema, which is dropped afterwards,
 * so no existing data is touched.
 */
class JdbcStoresTest {
    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static String schema;
    private static String url;
    private static String user;
    private static String password;
    private static Db db;

    @BeforeAll
    static void connect() throws Exception {
        String base = System.getenv("ECONSENT_TEST_DB_URL");
        Assumptions.assumeTrue(base != null && !base.isBlank(), "ECONSENT_TEST_DB_URL is not set: database tests skipped");
        user = System.getenv().getOrDefault("ECONSENT_TEST_DB_USER", "econsent");
        password = System.getenv().getOrDefault("ECONSENT_TEST_DB_PASSWORD", "");
        schema = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(base, user, password); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
        }
        url = base + (base.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        DataSource ds = new DataSource() {
            @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(url, user, password); }
            @Override public Connection getConnection(String u, String p) throws SQLException { return DriverManager.getConnection(url, u, p); }
            @Override public PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter(PrintWriter out) { }
            @Override public void setLoginTimeout(int seconds) { }
            @Override public int getLoginTimeout() { return 0; }
            @Override public Logger getParentLogger() { return Logger.getGlobal(); }
            @Override public <T> T unwrap(Class<T> iface) { throw new UnsupportedOperationException(); }
            @Override public boolean isWrapperFor(Class<?> iface) { return false; }
        };
        Flyway.configure().dataSource(ds).schemas(schema).locations("classpath:db/migration").load().migrate();
        db = new Db(ds);
    }

    @AfterAll
    static void drop() throws Exception {
        if (schema == null) return;
        String base = System.getenv("ECONSENT_TEST_DB_URL");
        try (Connection c = DriverManager.getConnection(base, user, password); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static String id() { return UUID.randomUUID().toString(); }

    private FormVersion version(String id) {
        FormVersion v = new FormVersion(id, "MII;T;1", "{\"t\":1}", "{\"p\":1}", FormVersionStatus.DRAFT, NOW);
        v.setValidity(List.of(PolicyValidity.of("2.16.1", "Alpha", 30, true), new PolicyValidity("2.16.2", "Beta", null, null, List.of("M"), PolicyValidity.MISSING)));
        v.setCreatedFrom("copy");
        return v;
    }

    private ConsentSession session(String id, String versionId) {
        return new ConsentSession(id, versionId, "Patient/1", "Org/1", "Max", "Klinik", NOW, NOW.plus(1, ChronoUnit.HOURS));
    }

    private StoredConsent consent(String id, String sessionId, String versionId) {
        TabletSubmission sub = new TabletSubmission();
        sub.setIdempotencyKey("k-" + id);
        sub.getAnswers().put("MII;M;1", Answer.YES);
        sub.getAnswers().put("MII;N;1", Answer.NO);
        SignaturePayload sig = new SignaturePayload();
        sig.setSignerName("Max Mustermann"); sig.setFormat("image/png"); sig.setImageBase64("AAEC");
        sub.setSignature(sig);
        sub.setSignedAt(NOW);
        return new StoredConsent(id, sessionId, versionId, "k-" + id, ConsentStatus.READY, "{\"resourceType\":\"Consent\"}", "hash",
                List.of("m1", "m2"), sub, NOW, NOW, "<div>text</div>", null);
    }

    private String prepareSession(JdbcFormVersionStore versions, JdbcSessionStore sessions) {
        String vid = id(), sid = id();
        versions.save(version(vid));
        sessions.save(session(sid, vid));
        return sid;
    }

    @Test
    @DisplayName("form versions: save, change status and validity, find, delete only drafts")
    void formVersions() {
        JdbcFormVersionStore store = new JdbcFormVersionStore(db);
        String id = id();
        store.save(version(id));
        FormVersion v = store.find(id).orElseThrow();
        assertEquals(FormVersionStatus.DRAFT, v.getStatus());
        assertEquals("MII;T;1", v.getTemplateKey());
        assertEquals(2, v.getValidity().size());
        assertEquals(30, v.getValidity().get(0).durationYears());
        assertNull(v.getValidity().get(1).durationYears());
        assertEquals("copy", v.getCreatedFrom());
        v.setStatus(FormVersionStatus.ACTIVE);
        v.setActivatedAt(NOW.plusSeconds(60));
        store.save(v);
        FormVersion again = store.find(id).orElseThrow();
        assertEquals(FormVersionStatus.ACTIVE, again.getStatus());
        assertEquals(NOW.plusSeconds(60), again.getActivatedAt());
        assertEquals(v.getTemplateSha256(), again.getTemplateSha256());
        store.delete(id);
        assertTrue(store.find(id).isPresent(), "an active version is never deleted");
        String draft = id();
        store.save(version(draft));
        store.delete(draft);
        assertTrue(store.find(draft).isEmpty());
        assertTrue(store.findAll().stream().anyMatch(x -> x.getId().equals(id)));
    }

    @Test
    @DisplayName("sessions: round trip and status change")
    void sessions() {
        JdbcFormVersionStore versions = new JdbcFormVersionStore(db);
        JdbcSessionStore sessions = new JdbcSessionStore(db);
        String sid = prepareSession(versions, sessions);
        ConsentSession s = sessions.find(sid).orElseThrow();
        assertEquals("Patient/1", s.getPatientRef());
        assertEquals(SessionStatus.OPEN, s.getStatus());
        assertEquals(NOW.plus(1, ChronoUnit.HOURS), s.getExpiresAt());
        s.setStatus(SessionStatus.SUBMITTED);
        sessions.save(s);
        assertEquals(SessionStatus.SUBMITTED, sessions.find(sid).orElseThrow().getStatus());
        assertTrue(sessions.find("nope").isEmpty());
    }

    @Test
    @DisplayName("consents: round trip, one per session, one countersignature, evidence is protected")
    void consents() {
        JdbcFormVersionStore versions = new JdbcFormVersionStore(db);
        JdbcSessionStore sessions = new JdbcSessionStore(db);
        JdbcConsentStore consents = new JdbcConsentStore(db);
        String sid = prepareSession(versions, sessions);
        String vid = sessions.find(sid).orElseThrow().getFormVersionId();
        StoredConsent first = consent(id(), sid, vid);
        assertEquals(first.getId(), consents.saveIfSessionHasNone(first).getId());
        StoredConsent second = consent(id(), sid, vid);
        assertEquals(first.getId(), consents.saveIfSessionHasNone(second).getId(), "the session keeps its first consent");

        StoredConsent read = consents.find(first.getId()).orElseThrow();
        assertEquals(ConsentStatus.READY, read.getStatus());
        assertEquals(List.of("m1", "m2"), read.getMessages());
        assertEquals(Answer.YES, read.getSubmission().getAnswers().get("MII;M;1"));
        assertEquals(Answer.NO, read.getSubmission().getAnswers().get("MII;N;1"));
        assertEquals("Max Mustermann", read.getSubmission().getSignature().getSignerName());
        assertEquals("AAEC", read.getSubmission().getSignature().getImageBase64());
        assertEquals(NOW, read.getSubmission().getSignedAt());
        assertEquals("<div>text</div>", read.getNarrativeHtml());
        assertEquals(WorkflowState.AWAITING_COUNTERSIGNATURE, read.getWorkflowState());
        assertEquals(first.getId(), consents.findBySession(sid).orElseThrow().getId());

        Countersignature cs = new Countersignature("c1", "Dr. A", "Arzt", "image/png", new byte[]{1, 2, 3}, NOW.plusSeconds(5), NOW.plusSeconds(6));
        StoredConsent done = consents.attachCountersignature(first.getId(), cs).orElseThrow();
        assertEquals(WorkflowState.COMPLETE, done.getWorkflowState());
        assertEquals("Dr. A", done.getCountersignature().getSignerName());
        assertArrayEquals(new byte[]{1, 2, 3}, done.getCountersignature().getImageData());
        Countersignature other = new Countersignature("c2", "Dr. B", "Arzt", "image/png", new byte[]{9}, NOW.plusSeconds(7), NOW.plusSeconds(8));
        assertEquals("Dr. A", consents.attachCountersignature(first.getId(), other).orElseThrow().getCountersignature().getSignerName());
        assertTrue(consents.attachCountersignature("nope", cs).isEmpty());

        assertThrows(Db.StorageException.class, () -> db.update("UPDATE stored_consent SET consent_json = 'changed' WHERE id = ?", ps -> ps.setString(1, first.getId())));
        assertThrows(Db.StorageException.class, () -> db.update("DELETE FROM stored_consent WHERE id = ?", ps -> ps.setString(1, first.getId())));
    }

    @Test
    @DisplayName("consents: two submissions at the same moment store exactly one")
    void concurrentSubmissions() throws Exception {
        JdbcFormVersionStore versions = new JdbcFormVersionStore(db);
        JdbcSessionStore sessions = new JdbcSessionStore(db);
        JdbcConsentStore consents = new JdbcConsentStore(db);
        String sid = prepareSession(versions, sessions);
        String vid = sessions.find(sid).orElseThrow().getFormVersionId();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            StoredConsent c = consent(id(), sid, vid);
            Callable<String> job = () -> { go.await(); return consents.saveIfSessionHasNone(c).getId(); };
            results.add(pool.submit(job));
        }
        go.countDown();
        List<String> ids = new ArrayList<>();
        for (Future<String> f : results) ids.add(f.get());
        pool.shutdown();
        assertEquals(1, ids.stream().distinct().count(), "all callers get the same stored consent");
        assertEquals(1, db.query("SELECT id FROM stored_consent WHERE session_id = ?", ps -> ps.setString(1, sid), rs -> rs.getString(1)).size());
    }

    @Test
    @DisplayName("pdfs: written once, found by consent and by hash, never changed")
    void pdfs() {
        JdbcFormVersionStore versions = new JdbcFormVersionStore(db);
        JdbcSessionStore sessions = new JdbcSessionStore(db);
        JdbcConsentStore consents = new JdbcConsentStore(db);
        JdbcPdfStore pdfs = new JdbcPdfStore(db);
        String sid = prepareSession(versions, sessions);
        StoredConsent c = consents.saveIfSessionHasNone(consent(id(), sid, sessions.find(sid).orElseThrow().getFormVersionId()));
        String hash = "ab" + UUID.randomUUID().toString().replace("-", "");
        ConsentPdf first = new ConsentPdf(c.getId(), new byte[]{37, 80, 68, 70}, hash, true, "sealed by test", NOW);
        assertEquals(hash, pdfs.saveIfAbsent(first).getSha256());
        ConsentPdf second = new ConsentPdf(c.getId(), new byte[]{1, 2}, "other", false, null, NOW);
        ConsentPdf stored = pdfs.saveIfAbsent(second);
        assertEquals(hash, stored.getSha256(), "the first PDF stays");
        assertArrayEquals(new byte[]{37, 80, 68, 70}, stored.getBytes());
        assertTrue(stored.isSealed());
        assertEquals(c.getId(), pdfs.findBySha256(hash.toUpperCase()).orElseThrow().getConsentId());
        assertTrue(pdfs.findByConsent("nope").isEmpty());
        assertThrows(Db.StorageException.class, () -> db.update("UPDATE consent_pdf SET sha256 = 'x' WHERE consent_id = ?", ps -> ps.setString(1, c.getId())));
    }

    @Test
    @DisplayName("policy catalog: save, update, order, delete")
    void catalog() {
        JdbcPolicyCatalogStore store = new JdbcPolicyCatalogStore(db);
        String code = "9.9." + System.nanoTime();
        store.save(new PolicyCatalogStore.Entry(PolicyValidity.of(code, "Alpha", 30, true), NOW));
        store.save(new PolicyCatalogStore.Entry(new PolicyValidity(code, "Alpha2", 5, false, List.of(), PolicyValidity.ENTERED), NOW));
        PolicyCatalogStore.Entry e = store.find(code).orElseThrow();
        assertEquals(5, e.validity().durationYears());
        assertFalse(e.validity().inclusiveEndDay());
        assertEquals("Alpha2", e.validity().display());
        assertNotNull(e.updatedAt());
        assertTrue(store.findAll().stream().anyMatch(x -> x.validity().code().equals(code)));
        assertTrue(store.delete(code));
        assertFalse(store.delete(code));
    }

    @Test
    @DisplayName("delivery queue: survives, updates and does not duplicate")
    void delivery() {
        JdbcFormVersionStore versions = new JdbcFormVersionStore(db);
        JdbcSessionStore sessions = new JdbcSessionStore(db);
        JdbcConsentStore consents = new JdbcConsentStore(db);
        JdbcDeliveryStore store = new JdbcDeliveryStore(db);
        String sid = prepareSession(versions, sessions);
        StoredConsent c = consents.saveIfSessionHasNone(consent(id(), sid, sessions.find(sid).orElseThrow().getFormVersionId()));
        DeliveryRecord r = store.putIfAbsent(new DeliveryRecord(c.getId(), "gics", NOW));
        assertEquals(DeliveryStatus.PENDING, r.getStatus());
        assertEquals(NOW, r.getNextAttemptAt());
        DeliveryRecord same = store.putIfAbsent(new DeliveryRecord(c.getId(), "gics", NOW.plusSeconds(99)));
        assertEquals(NOW, same.getCreatedAt(), "the existing record is returned");
        DeliveryRecord sent = DeliveryRecord.restore(c.getId(), "gics", DeliveryStatus.SENT, 2, null, NOW, null, NOW, "gICS ref", NOW);
        store.save(sent);
        DeliveryRecord read = store.find(c.getId(), "gics").orElseThrow();
        assertEquals(DeliveryStatus.SENT, read.getStatus());
        assertEquals(2, read.getAttempts());
        assertEquals("gICS ref", read.getRemoteRef());
        assertNull(read.getNextAttemptAt());
        assertTrue(store.find(c.getId(), "fhir").isEmpty());
        assertTrue(store.findAll().stream().anyMatch(x -> x.getConsentId().equals(c.getId())));
    }
}
