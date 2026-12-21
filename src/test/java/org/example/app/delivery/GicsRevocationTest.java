package org.example.app.delivery;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("gICS: a Widerruf is a withdrawal template plus invalidation of the old consent")
class GicsRevocationTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Duration T = Duration.ofSeconds(5);
    private static final String CONSENT_TEMPLATE = "MII;Patienteneinwilligung MII;1.7";
    private static final String BIOMAT = "MII;BIOMAT_erheben;1.1";

    private static String resource(String name) throws Exception {
        try (InputStream in = GicsRevocationTest.class.getResourceAsStream("/gics/" + name)) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static WithdrawalTemplate partial() throws Exception { return WithdrawalTemplate.parse(resource("teilwiderruf.json"), "partial"); }
    private static WithdrawalTemplate full() throws Exception { return WithdrawalTemplate.parse(resource("vollwiderruf.json"), "full"); }

    /** A Widerruf of the original consent "c-0" (signed 2026-12-18T10:00:00Z). */
    private static DeliveryPayload revocation(Map<String, Boolean> answers, List<String> withdrawn) {
        Map<String, List<String>> policies = new LinkedHashMap<>();
        policies.put("MII;BIOMAT_erheben;1.7", List.of(BIOMAT));
        policies.put("MII;MDAT_erheben;1.7", List.of("MII;MDAT_erheben;1.1", "MII;IDAT_erheben;1.0"));
        return new DeliveryPayload("c-1", CONSENT_TEMPLATE, "Patient/psn_4711", "Max Muster", "Klinik Testhausen", "{}",
                Instant.parse("2026-12-20T09:00:00Z"), answers, "UElH", "Max Muster", "Dr. Anna Beispiel", "Ärztin",
                Instant.parse("2026-12-20T09:05:00Z"), "RE9D", new byte[]{'%', 'P'}, "abc", true, List.of(), "c-0", "{}",
                Instant.parse("2026-12-18T10:00:00Z"), withdrawn, policies);
    }

    private static GicsSoapTarget target(TargetsTest.Fake f, GicsSoapTarget.Revocation r) {
        GicsSoapTarget t = new GicsSoapTarget(f.url(), HTTP, HttpAuth.none(), T, GicsSoapTarget.Settings.defaults());
        return r == null ? t : t.withRevocation(r);
    }

    @Test
    @DisplayName("the MII withdrawal templates are read: key, modules in order, policies")
    void parse() throws Exception {
        WithdrawalTemplate p = partial();
        assertEquals("MII;Teilwiderruf (kompatibel zu Patienteneinwilligung MII 1.7.2);1.1", p.key());
        assertEquals(16, p.modules().size());
        assertEquals("MII;Widerrufsintro_teilweise;3.1", p.modules().get(0).key(), "ordered by orderNumber");
        assertTrue(p.modules().get(0).policies().isEmpty());
        WithdrawalTemplate f = full();
        assertEquals(3, f.modules().size());
        assertTrue(f.modules().get(1).policies().contains(BIOMAT));
        assertThrows(IllegalArgumentException.class, () -> WithdrawalTemplate.parse("{\"templatesConsentTemplate\":[]}", "x"));
        assertThrows(IllegalArgumentException.class, () -> WithdrawalTemplate.parse("nonsense", "x"));
    }

    @Test
    @DisplayName("states: only modules that cover a withdrawn policy are WITHDRAWN, text modules are NOT_CHOSEN")
    void states() throws Exception {
        Map<String, String> s = partial().states(Set.of(BIOMAT), false);
        assertEquals("WITHDRAWN", s.get("MII;BIOMAT_Erhebungsende;3.1"));
        assertEquals("NOT_CHOSEN", s.get("MII;BIOMAT_Vernichtung;3.1"), "it covers other policies only");
        assertEquals("NOT_CHOSEN", s.get("MII;Widerrufsintro_teilweise;3.1"));
        assertEquals("NOT_CHOSEN", s.get("MII;PATDAT_Erhebungsende;3.1"));
        assertEquals(1L, s.values().stream().filter("WITHDRAWN"::equals).count());
        assertEquals("WITHDRAWN", partial().states(Set.of("MII;MDAT_erheben;1.1"), false).get("MII;PATDAT_Erhebungsende;3.1"));
    }

    @Test
    @DisplayName("a partial Widerruf sends the partial template as REVOCATION, no physician, and keeps the old consent valid")
    void partialDelivery() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            Map<String, Boolean> now = new LinkedHashMap<>();
            now.put("MII;BIOMAT_erheben;1.7", false);
            now.put("MII;MDAT_erheben;1.7", true);
            String ref = target(f, new GicsSoapTarget.Revocation(partial(), full(), "full", "invalidated")).deliver(revocation(now, List.of("MII;BIOMAT_erheben;1.7")));
            assertEquals(1, f.seen.size(), "partial: nothing is invalidated");
            String x = f.seen.get(0).body();
            assertTrue(x.contains("<cm2:addConsent>"));
            assertTrue(x.contains("<name>Teilwiderruf (kompatibel zu Patienteneinwilligung MII 1.7.2)</name>"), x);
            assertTrue(x.contains("<templateType>REVOCATION</templateType>"));
            assertTrue(x.contains("<name>BIOMAT_Erhebungsende</name><version>3.1</version></key><value><consentState>WITHDRAWN</consentState>"), x);
            assertTrue(x.contains("<name>PATDAT_Erhebungsende</name><version>3.1</version></key><value><consentState>NOT_CHOSEN</consentState>"), x);
            assertFalse(x.contains("physician"), "withdrawal templates take the participant's signature only");
            assertTrue(x.contains("<patientSignatureBase64>UElH</patientSignatureBase64>"));
            assertTrue(ref.startsWith("gICS Widerruf "), ref);
        }
    }

    @Test
    @DisplayName("a complete Widerruf sends the full template, then sets the old consent to quality type invalidated")
    void fullDelivery() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            Map<String, Boolean> now = new LinkedHashMap<>();
            now.put("MII;BIOMAT_erheben;1.7", false);
            now.put("MII;MDAT_erheben;1.7", false);
            String ref = target(f, new GicsSoapTarget.Revocation(partial(), full(), "full", "invalidated"))
                    .deliver(revocation(now, List.of("MII;BIOMAT_erheben;1.7", "MII;MDAT_erheben;1.7")));
            assertEquals(2, f.seen.size());
            String add = f.seen.get(0).body();
            assertTrue(add.contains("<name>Vollständiger Widerruf (kompatibel zu Patienteneinwilligung MII 1.7.2)</name>"), add);
            assertTrue(add.contains("<name>PATDAT_BIOMAT_KKDAT_Retro_Drittstaaten_komplett_widerrufen</name><version>1.2</version></key><value><consentState>WITHDRAWN</consentState>"), add);
            assertTrue(add.contains("<name>Widerrufsintro_vollstaendig</name><version>1.2</version></key><value><consentState>NOT_CHOSEN</consentState>"), add);
            String qc = f.seen.get(1).body();
            assertTrue(qc.contains("<cm2:setQCForConsent>"), qc);
            assertTrue(qc.contains("<consentDate>2026-12-18T10:00:00Z</consentDate>"), "the ORIGINAL signing time addresses the old consent");
            assertTrue(qc.contains("<name>Patienteneinwilligung MII</name><version>1.7</version>"), qc);
            assertTrue(qc.contains("<id>psn_4711</id><idType>Pseudonym</idType>"), qc);
            assertTrue(qc.contains("<type>invalidated</type>"), qc);
            assertTrue(qc.indexOf("<comment>") < qc.indexOf("<date>") && qc.indexOf("<date>") < qc.indexOf("<inspector>") && qc.indexOf("<inspector>") < qc.indexOf("<type>"), "schema order");
            assertTrue(ref.contains("ungültig gesetzt"), ref);
        }
    }

    @Test
    @DisplayName("invalidate=always also invalidates after a partial Widerruf, never does not")
    void modes() throws Exception {
        Map<String, Boolean> now = new LinkedHashMap<>();
        now.put("MII;BIOMAT_erheben;1.7", false);
        now.put("MII;MDAT_erheben;1.7", true);
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            target(f, new GicsSoapTarget.Revocation(partial(), null, "always", "invalidated")).deliver(revocation(now, List.of("MII;BIOMAT_erheben;1.7")));
            assertEquals(2, f.seen.size());
        }
        Map<String, Boolean> none = Map.of("MII;BIOMAT_erheben;1.7", false, "MII;MDAT_erheben;1.7", false);
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            target(f, new GicsSoapTarget.Revocation(partial(), null, "never", "invalidated")).deliver(revocation(none, List.of("MII;BIOMAT_erheben;1.7", "MII;MDAT_erheben;1.7")));
            assertEquals(1, f.seen.size());
            assertTrue(f.seen.get(0).body().contains("Teilwiderruf"), "without a full template the partial one withdraws everything");
        }
        assertThrows(IllegalArgumentException.class, () -> new GicsSoapTarget.Revocation(null, null, "sometimes", "invalidated"));
    }

    @Test
    @DisplayName("problems: not configured, nothing covered, gICS refuses the invalidation; a repeated send is fine")
    void problems() throws Exception {
        Map<String, Boolean> none = Map.of("MII;BIOMAT_erheben;1.7", false, "MII;MDAT_erheben;1.7", false);
        List<String> all = List.of("MII;BIOMAT_erheben;1.7", "MII;MDAT_erheben;1.7");
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            DeliveryException e = assertThrows(DeliveryException.class, () -> target(f, null).deliver(revocation(none, all)));
            assertFalse(e.isRetryable());
            assertEquals(0, f.seen.size(), "a Widerruf is never sent as an ordinary consent");
            DeliveryException e2 = assertThrows(DeliveryException.class, () -> target(f, new GicsSoapTarget.Revocation(partial(), null, "full", "invalidated"))
                    .deliver(revocation(Map.of("MII;X;1", false), List.of("MII;X;1"))));
            assertTrue(e2.getMessage().contains("covers"), e2.getMessage());
            assertEquals(0, f.seen.size());
        }
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> s.body().contains("setQCForConsent")
                    ? new Object[]{500, "<s:Envelope xmlns:s=\"x\"><s:Body><s:Fault><faultstring>unknown consent</faultstring></s:Fault></s:Body></s:Envelope>"}
                    : new Object[]{200, "<ok/>"};
            DeliveryException e = assertThrows(DeliveryException.class, () -> target(f, new GicsSoapTarget.Revocation(partial(), full(), "full", "invalidated")).deliver(revocation(none, all)));
            assertTrue(e.getMessage().contains("unknown consent"), e.getMessage());
        }
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> s.body().contains("addConsent")
                    ? new Object[]{500, "<s:Envelope xmlns:s=\"x\"><s:Body><s:Fault><faultstring>Consent already exists</faultstring></s:Fault></s:Body></s:Envelope>"}
                    : new Object[]{200, "<ok/>"};
            String ref = target(f, new GicsSoapTarget.Revocation(partial(), full(), "full", "invalidated")).deliver(revocation(none, all));
            assertEquals(2, f.seen.size(), "the withdrawal was there already, the invalidation is still done");
            assertTrue(ref.contains("ungültig gesetzt"), ref);
        }
    }
}
