package org.example.app.delivery;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("gICS pre-check: is there already a consent? (read only)")
class GicsExistingConsentTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Duration T = Duration.ofSeconds(5);
    private static final String TEMPLATE = "MII;Patienteneinwilligung MII;1.7";

    private static GicsSoapTarget target(TargetsTest.Fake f) { return new GicsSoapTarget(f.url(), HTTP, HttpAuth.none(), T, GicsSoapTarget.Settings.defaults()); }

    /** The element order of the gICS schema: consentDates (with module keys!) comes before the consent key. */
    private static String answer(String qc, String state1, String state2) {
        return "<S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns2:getCurrentConsentForSignerIdsAndCTResponse xmlns:ns2=\"http://cm2.ttp.ganimed.icmvc.emau.org/\"><return>"
                + "<consentDates><moduleExpirations><entry><key><domainName>MII</domainName><name>DECOY</name><version>1.0</version></key><value>2031-12-18T10:00:00Z</value></entry></moduleExpirations></consentDates>"
                + "<key><consentDate>2026-12-18T10:00:00Z</consentDate><consentTemplateKey><domainName>MII</domainName><name>Patienteneinwilligung MII</name><version>1.6</version></consentTemplateKey>"
                + "<signerIds><id>psn_4711</id><idType>Pseudonym</idType></signerIds></key>"
                + "<moduleStates><entry><key><domainName>MII</domainName><name>PATDAT</name><version>1.0</version></key><value><consentState>" + state1 + "</consentState><key><domainName>MII</domainName><name>PATDAT</name><version>1.0</version></key></value></entry>"
                + "<entry><key><domainName>MII</domainName><name>BIOMAT</name><version>1.0</version></key><value><consentState>" + state2 + "</consentState></value></entry></moduleStates>"
                + (qc == null ? "" : "<qualityControl><type>" + qc + "</type></qualityControl>")
                + "<templateType>CONSENT</templateType></return></ns2:getCurrentConsentForSignerIdsAndCTResponse></S:Body></S:Envelope>";
    }

    @Test
    @DisplayName("a valid consent: date, found template version and module answers are read from the right elements")
    void valid() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, answer("not_checked", "ACCEPTED", "DECLINED")};
            ExistingConsent e = target(f).existingConsent("Patient/psn_4711", TEMPLATE);
            assertEquals(ExistingConsent.VALID, e.state());
            assertEquals("2026-12-18T10:00:00Z", e.signedAt());
            assertEquals("MII;Patienteneinwilligung MII;1.6", e.templateKey(), "any version is found");
            assertEquals(1L, e.count("ACCEPTED"));
            assertEquals(1L, e.count("DECLINED"));
            assertEquals(2, e.moduleStates().size(), "the decoy key of consentDates is not a module");
            assertEquals("not_checked", e.qualityType());
        }
    }

    @Test
    @DisplayName("the request asks only for reading: right operation, signer id without prefix, any version")
    void request() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, answer(null, "ACCEPTED", "ACCEPTED")};
            target(f).existingConsent("Patient/psn_4711", TEMPLATE);
            String body = f.seen.get(0).body();
            assertTrue(body.contains("<cm2:getCurrentConsentForSignerIdsAndCT>"));
            assertTrue(body.contains("<id>psn_4711</id>") && body.contains("<idType>Pseudonym</idType>"));
            assertTrue(body.contains("<ignoreVersionNumber>true</ignoreVersionNumber>"));
            assertFalse(body.contains("addConsent") || body.contains("setQC"), "never writes");
            assertEquals(1, f.seen.size());
        }
    }

    @Test
    @DisplayName("an invalidated consent (complete withdrawal) is INVALID, a missing one is NONE")
    void invalidAndNone() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, answer("invalidated", "ACCEPTED", "ACCEPTED")};
            assertEquals(ExistingConsent.INVALID, target(f).existingConsent("Patient/psn_4711", TEMPLATE).state());
            f.handler = s -> new Object[]{200, "<S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns2:getCurrentConsentForSignerIdsAndCTResponse xmlns:ns2=\"http://cm2.ttp.ganimed.icmvc.emau.org/\"/></S:Body></S:Envelope>"};
            assertEquals(ExistingConsent.NONE, target(f).existingConsent("Patient/psn_4711", TEMPLATE).state());
        }
    }

    @Test
    @DisplayName("a SOAP fault, an HTTP error and a bad template key are errors, not answers")
    void errors() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{500, "<S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><S:Fault><faultstring>unknown template</faultstring></S:Fault></S:Body></S:Envelope>"};
            DeliveryException e = assertThrows(DeliveryException.class, () -> target(f).existingConsent("Patient/psn_4711", TEMPLATE));
            assertTrue(e.getMessage().contains("unknown template"));
            f.handler = s -> new Object[]{503, "down"};
            assertThrows(DeliveryException.class, () -> target(f).existingConsent("Patient/psn_4711", TEMPLATE));
            assertThrows(DeliveryException.class, () -> target(f).existingConsent("Patient/psn_4711", "no-key"));
            assertThrows(DeliveryException.class, () -> target(f).existingConsent("", TEMPLATE));
        }
    }
}
