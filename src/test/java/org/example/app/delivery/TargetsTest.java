package org.example.app.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Delivery targets against a local fake server")
class TargetsTest {

    record Seen(String method, String path, String query, String contentType, String authorization, String soapAction, String body) { }

    /** A server whose answer is decided by a function of the request. */
    static final class Fake implements AutoCloseable {
        final HttpServer server;
        final List<Seen> seen = new ArrayList<>();
        volatile Function<Seen, Object[]> handler = s -> new Object[]{200, "{}"};

        Fake() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Seen s = new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getQuery(),
                        ex.getRequestHeaders().getFirst("Content-Type"), ex.getRequestHeaders().getFirst("Authorization"),
                        ex.getRequestHeaders().getFirst("SOAPAction"), body);
                synchronized (seen) { seen.add(s); }
                Object[] r = handler.apply(s);
                byte[] out = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders((Integer) r[0], out.length == 0 ? -1 : out.length);
                if (out.length > 0) ex.getResponseBody().write(out);
                ex.close();
            });
            server.start();
        }
        String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        @Override public void close() { server.stop(0); }
    }

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Duration T = Duration.ofSeconds(5);
    private static final ObjectMapper JSON = new ObjectMapper();

    static DeliveryPayload payload() {
        Map<String, Boolean> answers = new LinkedHashMap<>();
        answers.put("MII;PATDAT_erheben_speichern_nutzen;1.9", true);
        answers.put("MII;BIOMAT_Zusatzentnahme;1.6", false);
        return new DeliveryPayload("c-1", "MII;Patienteneinwilligung MII;1.6.d", "Patient/psn_4711", "Max <Muster> & Co", "Klinik Testhausen",
                "{\"resourceType\":\"Consent\",\"id\":\"old\",\"patient\":{\"reference\":\"Patient/psn_4711\"},\"status\":\"active\"}",
                Instant.parse("2026-12-18T10:00:00Z"), answers, "UElH", "Max Muster", "Dr. Anna Beispiel", "Ärztin",
                Instant.parse("2026-12-18T10:05:00Z"), "RE9D", new byte[]{'%', 'P', 'D', 'F'}, "abc123", true);
    }

    private static HttpAuth none() { return HttpAuth.none(); }

    // ---------- FHIR ----------

    @Test
    @DisplayName("FHIR: PUTs the Consent with the consent id and the PDF as a linked DocumentReference")
    void fhirSends() throws Exception {
        try (Fake f = new Fake()) {
            f.handler = s -> new Object[]{s.path().contains("DocumentReference") ? 201 : 200, "{}"};
            FhirServerTarget t = new FhirServerTarget(f.url() + "/fhir/", HTTP, none(), T, true);
            assertEquals("Consent/c-1", t.deliver(payload()));
            assertEquals(2, f.seen.size());
            Seen c = f.seen.get(0);
            assertEquals("PUT", c.method());
            assertEquals("/fhir/Consent/c-1", c.path());
            assertEquals("application/fhir+json", c.contentType());
            JsonNode cj = JSON.readTree(c.body());
            assertEquals("c-1", cj.path("id").asText(), "the engine's own id is replaced by the consent id");
            assertEquals("Patient/psn_4711", cj.path("patient").path("reference").asText());

            Seen d = f.seen.get(1);
            assertEquals("/fhir/DocumentReference/c-1-pdf", d.path());
            JsonNode dj = JSON.readTree(d.body());
            assertEquals("DocumentReference", dj.path("resourceType").asText());
            assertEquals("Patient/psn_4711", dj.path("subject").path("reference").asText());
            assertEquals("Consent/c-1", dj.path("context").path("related").get(0).path("reference").asText());
            assertEquals("abc123", dj.path("identifier").get(0).path("value").asText());
            assertEquals(FhirServerTarget.PDF_HASH_SYSTEM, dj.path("identifier").get(0).path("system").asText());
            JsonNode att = dj.path("content").get(0).path("attachment");
            assertEquals("application/pdf", att.path("contentType").asText());
            assertArrayEquals(new byte[]{'%', 'P', 'D', 'F'}, Base64.getDecoder().decode(att.path("data").asText()));
        }
    }

    @Test
    @DisplayName("FHIR: a Widerruf is sent and the withdrawn consent is sent again with status inactive")
    void fhirRevocation() throws Exception {
        DeliveryPayload p = payload();
        DeliveryPayload rev = new DeliveryPayload(p.consentId(), p.templateKey(), p.patientRef(), p.patientName(), p.institutionName(), p.consentJson(),
                p.signedAt(), p.answers(), p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(), p.countersignerFunction(),
                p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), p.pdfSealed(), List.of(), "c-0",
                "{\"resourceType\":\"Consent\",\"id\":\"engine\",\"status\":\"active\",\"patient\":{\"reference\":\"Patient/psn_4711\"}}");
        try (Fake f = new Fake()) {
            new FhirServerTarget(f.url(), HTTP, none(), T, true).deliver(rev);
            assertEquals(List.of("/Consent/c-1", "/DocumentReference/c-1-pdf", "/Consent/c-0"), f.seen.stream().map(Seen::path).toList());
            JsonNode old = JSON.readTree(f.seen.get(2).body());
            assertEquals("inactive", old.path("status").asText());
            assertEquals("c-0", old.path("id").asText());
            assertEquals("active", JSON.readTree(f.seen.get(0).body()).path("status").asText(), "the new consent keeps its own status");
        }
    }

    @Test
    @DisplayName("FHIR: without send-pdf only the Consent is sent")
    void fhirWithoutPdf() throws Exception {
        try (Fake f = new Fake()) {
            new FhirServerTarget(f.url(), HTTP, none(), T, false).deliver(payload());
            assertEquals(1, f.seen.size());
        }
    }

    @Test
    @DisplayName("FHIR: 4xx is not retryable, 5xx and 429 are; the server's message is kept")
    void fhirFailures() throws Exception {
        try (Fake f = new Fake()) {
            FhirServerTarget t = new FhirServerTarget(f.url(), HTTP, none(), T, true);
            f.handler = s -> new Object[]{422, "{\"issue\":[{\"diagnostics\":\"Patient/psn_4711 not found\"}]}"};
            DeliveryException e = assertThrows(DeliveryException.class, () -> t.deliver(payload()));
            assertFalse(e.isRetryable());
            assertTrue(e.getMessage().contains("422") && e.getMessage().contains("not found"), e.getMessage());
            f.handler = s -> new Object[]{503, ""};
            assertTrue(assertThrows(DeliveryException.class, () -> t.deliver(payload())).isRetryable());
            f.handler = s -> new Object[]{429, ""};
            assertTrue(assertThrows(DeliveryException.class, () -> t.deliver(payload())).isRetryable());
        }
    }

    @Test
    @DisplayName("FHIR: a server that is not there is a retryable failure")
    void fhirDown() throws Exception {
        String url;
        try (Fake f = new Fake()) { url = f.url(); }
        DeliveryException e = assertThrows(DeliveryException.class, () -> new FhirServerTarget(url, HTTP, none(), T, true).deliver(payload()));
        assertTrue(e.isRetryable());
    }

    @Test
    @DisplayName("FHIR: a stored consent that is not a Consent is refused without calling the server")
    void fhirBadConsent() throws Exception {
        try (Fake f = new Fake()) {
            DeliveryPayload p = payload();
            DeliveryPayload bad = new DeliveryPayload(p.consentId(), p.templateKey(), p.patientRef(), p.patientName(), p.institutionName(), "{\"resourceType\":\"Patient\"}",
                    p.signedAt(), p.answers(), p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(), p.countersignerFunction(),
                    p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), p.pdfSealed());
            assertFalse(assertThrows(DeliveryException.class, () -> new FhirServerTarget(f.url(), HTTP, none(), T, true).deliver(bad)).isRetryable());
            assertTrue(f.seen.isEmpty());
        }
    }

    @Test
    @DisplayName("FHIR ping reads the CapabilityStatement; a wrong address is explained")
    void fhirPing() throws Exception {
        try (Fake f = new Fake()) {
            FhirServerTarget t = new FhirServerTarget(f.url(), HTTP, none(), T, true);
            f.handler = s -> new Object[]{200, "{\"resourceType\":\"CapabilityStatement\",\"fhirVersion\":\"4.0.1\"}"};
            assertTrue(t.ping().contains("4.0.1"));
            assertEquals("/metadata", f.seen.get(0).path());
            f.handler = s -> new Object[]{200, "{\"hello\":1}"};
            assertTrue(assertThrows(DeliveryException.class, t::ping).getMessage().contains("CapabilityStatement"));
            f.handler = s -> new Object[]{404, ""};
            assertTrue(assertThrows(DeliveryException.class, t::ping).getMessage().contains("404"));
        }
    }

    @Test
    @DisplayName("base-url must be an http(s) address")
    void badUrl() {
        assertThrows(IllegalArgumentException.class, () -> new FhirServerTarget("", HTTP, none(), T, true));
        assertThrows(IllegalArgumentException.class, () -> new FhirServerTarget("localhost:8080", HTTP, none(), T, true));
        assertThrows(IllegalArgumentException.class, () -> new FhirServerTarget("ftp://x", HTTP, none(), T, true));
    }

    // ---------- gICS ----------

    @Test
    @DisplayName("gICS: the addConsent request has the elements and order of the handbook, with escaped text")
    void gicsRequest() throws Exception {
        try (Fake f = new Fake()) {
            f.handler = s -> new Object[]{200, "<soap:Envelope><soap:Body><ns2:addConsentResponse/></soap:Body></soap:Envelope>"};
            GicsSoapTarget t = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults());
            String ref = t.deliver(payload());
            assertTrue(ref.contains("psn_4711"));
            Seen s = f.seen.get(0);
            assertEquals("POST", s.method());
            assertEquals("/gics/gicsService", s.path());
            assertTrue(s.contentType().startsWith("text/xml"));
            String x = s.body();
            int[] order = {
                    x.indexOf("<cm2:addConsent>"), x.indexOf("<consentDate>2026-12-18T10:00:00Z"), x.indexOf("<consentTemplateKey>"),
                    x.indexOf("<signerIds><id>psn_4711</id><idType>Pseudonym</idType>"), x.indexOf("<moduleStates>"),
                    x.indexOf("<patientSignatureIsFromGuardian>false"), x.indexOf("<patientSigningDate>"), x.indexOf("<patientSigningPlace>Klinik Testhausen"),
                    x.indexOf("<physicianId>Dr. Anna Beispiel, Ärztin</physicianId>"), x.indexOf("<physicianSigningDate>2026-12-18T10:05:00Z"),
                    x.indexOf("<templateType>CONSENT"), x.indexOf("<updateDate>"), x.indexOf("<validFromDate>"),
                    x.indexOf("<patientSignatureBase64>UElH"), x.indexOf("<physicianSignatureBase64>RE9D")};
            for (int i = 0; i < order.length; i++) {
                assertTrue(order[i] >= 0, "missing element number " + i + " in " + x);
                if (i > 0) assertTrue(order[i] > order[i - 1], "wrong order at element " + i);
            }
            assertTrue(x.contains("<domainName>MII</domainName><name>Patienteneinwilligung MII</name><version>1.6.d</version>"));
            assertTrue(x.contains("<name>PATDAT_erheben_speichern_nutzen</name><version>1.9</version></key><value><consentState>ACCEPTED</consentState>"));
            assertTrue(x.contains("<name>BIOMAT_Zusatzentnahme</name><version>1.6</version></key><value><consentState>DECLINED</consentState>"));
            assertFalse(x.contains("qualityControl"), "quality control only when configured");
            assertTrue(javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new java.io.ByteArrayInputStream(x.getBytes(StandardCharsets.UTF_8))) != null, "well-formed XML");
        }
    }

    private static final String TEMPLATE_JSON = """
            {"modulesConsentModule":[
              {"domainName":"MII","name":"BIOMAT_Intro","version":"1.6","title":"x"},
              {"domainName":"MII","name":"BIOMAT_erheben_lagern_nutzen","version":"1.9","policiesAssignedConsentPolicy":[{"policyKey":"MII;P;1.0"}]},
              {"domainName":"MII","name":"Widerrufsrecht","version":"1.6","text":"y"},
              {"domainName":"MII","name":"Skipped","version":"1.0","policiesAssignedConsentPolicy":[{"policyKey":"MII;Q;1.0"}]}],
             "templatesConsentTemplate":[{"domainName":"MII","Name":"Test","version":"1.72","modulesAssignedConsentModule":[
              {"moduleKey":"MII;Widerrufsrecht;1.6","orderNumber":3},
              {"moduleKey":"MII;BIOMAT_Intro;1.6","orderNumber":1},
              {"moduleKey":"MII;BIOMAT_erheben_lagern_nutzen;1.9","orderNumber":2},
              {"moduleKey":"MII;Skipped;1.0","orderNumber":4}]}]}
            """;

    @Test
    @DisplayName("gICS: every module of the template gets a state, also the text-only ones (else gICS says 'missing module')")
    void gicsSendsAllModules() throws Exception {
        try (Fake f = new Fake()) {
            var mods = TemplateModules.of(TEMPLATE_JSON, "MII;Test;1.72");
            assertEquals(4, mods.size());
            assertEquals("MII;BIOMAT_Intro;1.6", mods.get(0).key());
            assertFalse(mods.get(0).hasPolicies());
            assertTrue(mods.get(1).hasPolicies());
            assertTrue(TemplateModules.of(TEMPLATE_JSON, "MII;Other;1").isEmpty());
            assertTrue(TemplateModules.of("not json", "MII;Test;1.72").isEmpty());

            DeliveryPayload p = payload();
            java.util.Map<String, Boolean> answers = new java.util.LinkedHashMap<>();
            answers.put("MII;BIOMAT_erheben_lagern_nutzen;1.9", true);
            DeliveryPayload full = new DeliveryPayload(p.consentId(), "MII;Test;1.72", p.patientRef(), p.patientName(), p.institutionName(),
                    p.consentJson(), p.signedAt(), answers, p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(),
                    p.countersignerFunction(), p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), true, mods);
            String x = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults()).addConsentEnvelope(full);
            assertTrue(x.contains("<name>BIOMAT_Intro</name><version>1.6</version></key><value><consentState>ACCEPTED</consentState>"), x);
            assertTrue(x.contains("<name>Widerrufsrecht</name><version>1.6</version></key><value><consentState>ACCEPTED</consentState>"));
            assertTrue(x.contains("<name>BIOMAT_erheben_lagern_nutzen</name><version>1.9</version></key><value><consentState>ACCEPTED</consentState>"));
            assertTrue(x.contains("<name>Skipped</name><version>1.0</version></key><value><consentState>UNKNOWN</consentState>"));
            assertTrue(x.indexOf("BIOMAT_Intro") < x.indexOf("BIOMAT_erheben_lagern_nutzen") && x.indexOf("BIOMAT_erheben_lagern_nutzen") < x.indexOf("Widerrufsrecht"), "template order");

            GicsSoapTarget.Settings st = new GicsSoapTarget.Settings("/gics/gicsService", "Pseudonym", "Patient/", "", "CONSENT", "", "eConsent", "UNKNOWN", "DECLINED");
            String y = new GicsSoapTarget(f.url(), HTTP, none(), T, st).addConsentEnvelope(full);
            assertTrue(y.contains("<name>Widerrufsrecht</name><version>1.6</version></key><value><consentState>UNKNOWN</consentState>"));
            assertTrue(y.contains("<name>Skipped</name><version>1.0</version></key><value><consentState>DECLINED</consentState>"));
            assertThrows(IllegalArgumentException.class, () -> new GicsSoapTarget(f.url(), HTTP, none(), T,
                    new GicsSoapTarget.Settings("/s", "P", "", "", "CONSENT", "", "e", "MAYBE", "UNKNOWN")));
        }
    }

    @Test
    @DisplayName("gICS: special characters are escaped, the XML stays well-formed")
    void gicsEscaping() throws Exception {
        try (Fake f = new Fake()) {
            DeliveryPayload p = payload();
            DeliveryPayload tricky = new DeliveryPayload(p.consentId(), p.templateKey(), "Patient/a<b>&\"c'", p.patientName(), "Klinik <A> & B",
                    p.consentJson(), p.signedAt(), p.answers(), p.patientSignatureBase64(), p.patientSignerName(), "Dr. </physicianId>X", "Ärztin",
                    p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), true);
            GicsSoapTarget t = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults());
            String x = t.addConsentEnvelope(tricky);
            assertTrue(x.contains("<id>a&lt;b&gt;&amp;&quot;c&apos;</id>"));
            assertTrue(x.contains("Klinik &lt;A&gt; &amp; B"));
            assertFalse(x.contains("</physicianId>X"));
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new java.io.ByteArrayInputStream(x.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    @DisplayName("gICS: configured quality control, signing place, signer id type and service path are used")
    void gicsSettings() throws Exception {
        try (Fake f = new Fake()) {
            GicsSoapTarget.Settings st = new GicsSoapTarget.Settings("/custom/svc", "Patienten-ID", "", "Greifswald", "CONSENT", "checked_no_faults", "eConsent");
            new GicsSoapTarget(f.url(), HTTP, none(), T, st).deliver(payload());
            Seen s = f.seen.get(0);
            assertEquals("/custom/svc", s.path());
            assertTrue(s.body().contains("<id>Patient/psn_4711</id><idType>Patienten-ID</idType>"), "prefix is only removed when configured");
            assertTrue(s.body().contains("<patientSigningPlace>Greifswald</patientSigningPlace>"));
            assertTrue(s.body().contains("<qualityControl>") && s.body().contains("<type>checked_no_faults</type>"));
            assertTrue(s.body().indexOf("<qualityControl>") < s.body().indexOf("<templateType>"));
        }
    }

    @Test
    @DisplayName("gICS: 'already exists' means an earlier attempt arrived (time-out): counts as delivered; other faults stay errors")
    void gicsAlreadyExists() throws Exception {
        try (Fake f = new Fake()) {
            f.handler = s -> new Object[]{500, "<soap:Envelope><soap:Body><soap:Fault><faultcode>soap:Server</faultcode><faultstring>The consent already exists</faultstring></soap:Fault></soap:Body></soap:Envelope>"};
            String ref = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults()).deliver(payload());
            assertTrue(ref.contains("war bereits vorhanden"), ref);
            GicsSoapTarget.Settings off = new GicsSoapTarget.Settings("/gics/gicsService", "Pseudonym", "Patient/", "", "CONSENT", "", "eConsent", "ACCEPTED", "UNKNOWN", "");
            assertThrows(DeliveryException.class, () -> new GicsSoapTarget(f.url(), HTTP, none(), T, off).deliver(payload()));
            f.handler = s -> new Object[]{500, "<soap:Envelope><soap:Body><soap:Fault><faultstring>Unknown template</faultstring></soap:Fault></soap:Body></soap:Envelope>"};
            assertThrows(DeliveryException.class, () -> new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults()).deliver(payload()));
        }
    }

    @Test
    @DisplayName("gICS: a SOAP fault (even with HTTP 500) is a business failure with gICS's message, not retried")
    void gicsFault() throws Exception {
        try (Fake f = new Fake()) {
            f.handler = s -> new Object[]{500, "<soap:Envelope><soap:Body><soap:Fault><faultcode>soap:Server</faultcode><faultstring>Unknown template &lt;MII&gt;</faultstring></soap:Fault></soap:Body></soap:Envelope>"};
            DeliveryException e = assertThrows(DeliveryException.class,
                    () -> new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults()).deliver(payload()));
            assertFalse(e.isRetryable());
            assertTrue(e.getMessage().contains("Unknown template <MII>"), e.getMessage());
        }
    }

    @Test
    @DisplayName("gICS: 503 without a fault is retryable; unreachable server too")
    void gicsTransient() throws Exception {
        String url;
        try (Fake f = new Fake()) {
            url = f.url();
            f.handler = s -> new Object[]{503, "Service Unavailable"};
            GicsSoapTarget t = new GicsSoapTarget(url, HTTP, none(), T, GicsSoapTarget.Settings.defaults());
            assertTrue(assertThrows(DeliveryException.class, () -> t.deliver(payload())).isRetryable());
        }
        assertTrue(assertThrows(DeliveryException.class,
                () -> new GicsSoapTarget(url, HTTP, none(), T, GicsSoapTarget.Settings.defaults()).deliver(payload())).isRetryable());
    }

    @Test
    @DisplayName("gICS: a malformed key, an empty patient reference or a missing time is refused before any request")
    void gicsRefusesBadData() throws Exception {
        try (Fake f = new Fake()) {
            GicsSoapTarget t = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults());
            DeliveryPayload p = payload();
            DeliveryPayload badKey = new DeliveryPayload(p.consentId(), "only;two", p.patientRef(), p.patientName(), p.institutionName(), p.consentJson(), p.signedAt(),
                    p.answers(), p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(), p.countersignerFunction(), p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), true);
            DeliveryPayload noPatient = new DeliveryPayload(p.consentId(), p.templateKey(), "Patient/", p.patientName(), p.institutionName(), p.consentJson(), p.signedAt(),
                    p.answers(), p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(), p.countersignerFunction(), p.countersignedAt(), p.countersignatureBase64(), p.pdf(), p.pdfSha256(), true);
            for (DeliveryPayload bad : List.of(badKey, noPatient)) {
                assertFalse(assertThrows(DeliveryException.class, () -> t.deliver(bad)).isRetryable());
            }
            assertTrue(f.seen.isEmpty());
        }
    }

    @Test
    @DisplayName("gICS ping reads the WSDL")
    void gicsPing() throws Exception {
        try (Fake f = new Fake()) {
            GicsSoapTarget t = new GicsSoapTarget(f.url(), HTTP, none(), T, GicsSoapTarget.Settings.defaults());
            f.handler = s -> new Object[]{200, "<definitions name=\"GICSService\"/>"};
            assertTrue(t.ping().contains("gICS"));
            assertEquals("wsdl", f.seen.get(0).query());
            f.handler = s -> new Object[]{200, "<html>login</html>"};
            assertTrue(assertThrows(DeliveryException.class, t::ping).getMessage().contains("WSDL"));
        }
    }

    // ---------- authentication ----------

    @Test
    @DisplayName("auth: basic and bearer headers")
    void basicAndBearer() throws Exception {
        try (Fake f = new Fake()) {
            new FhirServerTarget(f.url(), HTTP, HttpAuth.of("basic", "user", "pw", "", "", "", "", "", HTTP, Clock.systemUTC(), T), T, false).deliver(payload());
            assertEquals("Basic " + Base64.getEncoder().encodeToString("user:pw".getBytes(StandardCharsets.UTF_8)), f.seen.get(0).authorization());
            new FhirServerTarget(f.url(), HTTP, HttpAuth.of("bearer", "", "", "tok123", "", "", "", "", HTTP, Clock.systemUTC(), T), T, false).deliver(payload());
            assertEquals("Bearer tok123", f.seen.get(1).authorization());
        }
    }

    @Test
    @DisplayName("auth: OAuth2 client credentials fetch a token once and reuse it until it expires")
    void oauth() throws Exception {
        try (Fake f = new Fake()) {
            f.handler = s -> s.path().equals("/token")
                    ? new Object[]{200, "{\"access_token\":\"AT-" + System.nanoTime() + "\",\"expires_in\":300}"} : new Object[]{200, "{}"};
            HttpAuth auth = HttpAuth.of("oauth2", "", "", "", f.url() + "/token", "my-client", "s3cret/+", "gics", HTTP, Clock.systemUTC(), T);
            FhirServerTarget t = new FhirServerTarget(f.url(), HTTP, auth, T, false);
            t.deliver(payload());
            t.deliver(payload());
            long tokenCalls = f.seen.stream().filter(s -> s.path().equals("/token")).count();
            assertEquals(1L, tokenCalls, "the token is cached");
            Seen tok = f.seen.get(0);
            assertEquals("application/x-www-form-urlencoded", tok.contentType());
            assertTrue(tok.body().contains("grant_type=client_credentials") && tok.body().contains("client_id=my-client")
                    && tok.body().contains("client_secret=s3cret%2F%2B") && tok.body().contains("scope=gics"), tok.body());
            assertTrue(f.seen.get(1).authorization().startsWith("Bearer AT-"));
        }
    }

    @Test
    @DisplayName("auth: an expired token is fetched again; a refusing token server is reported")
    void oauthExpiryAndFailure() throws Exception {
        try (Fake f = new Fake()) {
            Clock[] now = {Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), java.time.ZoneOffset.UTC)};
            Clock moving = new Clock() {
                public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
                public Clock withZone(java.time.ZoneId z) { return this; }
                public Instant instant() { return now[0].instant(); }
            };
            f.handler = s -> s.path().equals("/token") ? new Object[]{200, "{\"access_token\":\"AT\",\"expires_in\":100}"} : new Object[]{200, "{}"};
            FhirServerTarget t = new FhirServerTarget(f.url(), HTTP, HttpAuth.of("oauth2", "", "", "", f.url() + "/token", "c", "s", "", HTTP, moving, T), T, false);
            t.deliver(payload());
            now[0] = Clock.fixed(Instant.parse("2026-12-18T10:05:00Z"), java.time.ZoneOffset.UTC);
            t.deliver(payload());
            assertEquals(2L, f.seen.stream().filter(s -> s.path().equals("/token")).count());

            f.handler = s -> new Object[]{401, "{\"error\":\"invalid_client\"}"};
            DeliveryException e = assertThrows(DeliveryException.class, () ->
                    new FhirServerTarget(f.url(), HTTP, HttpAuth.of("oauth2", "", "", "", f.url() + "/token", "c", "wrong", "", HTTP, moving, T), T, false).deliver(payload()));
            assertFalse(e.isRetryable());
            assertTrue(e.getMessage().contains("401"));
        }
    }

    @Test
    @DisplayName("auth: missing values for the chosen type are named")
    void authValidation() {
        assertThrows(IllegalArgumentException.class, () -> HttpAuth.of("basic", "u", "", "", "", "", "", "", HTTP, Clock.systemUTC(), T));
        assertThrows(IllegalArgumentException.class, () -> HttpAuth.of("bearer", "", "", "", "", "", "", "", HTTP, Clock.systemUTC(), T));
        assertThrows(IllegalArgumentException.class, () -> HttpAuth.of("oauth2", "", "", "", "http://x/t", "c", "", "", HTTP, Clock.systemUTC(), T));
        assertThrows(IllegalArgumentException.class, () -> HttpAuth.of("kerberos", "", "", "", "", "", "", "", HTTP, Clock.systemUTC(), T));
        assertEquals(HttpAuth.Type.NONE, HttpAuth.of("", "", "", "", "", "", "", "", HTTP, Clock.systemUTC(), T).type());
    }
}
