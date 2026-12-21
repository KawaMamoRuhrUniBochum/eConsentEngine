package org.example.app.delivery;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("gICS: legal representatives sign as parent_1 / parent_2")
class GicsGuardianTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Duration T = Duration.ofSeconds(5);

    private static DeliveryPayload payload(List<DeliveryPayload.GuardianSignature> guardians) {
        Map<String, Boolean> answers = new LinkedHashMap<>();
        answers.put("MII;BIOMAT_erheben;1.7", true);
        boolean g = !guardians.isEmpty();
        return new DeliveryPayload("c-1", "MII;Patienteneinwilligung MII (Eltern/Sorgeberechtigte);1.1", "Patient/psn_4711", "Kind Muster", "Klinik Testhausen",
                "{}", Instant.parse("2026-12-18T10:00:00Z"), answers, g ? null : "UElH", g ? null : "Kind Muster", "Dr. Anna Beispiel", "Ärztin",
                Instant.parse("2026-12-18T10:05:00Z"), "RE9D", new byte[]{'%', 'P'}, "abc", true, List.of(), null, null, null, List.of(), Map.of(), guardians);
    }

    private static String send(DeliveryPayload p) throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, "<soap:Envelope><soap:Body><ns2:addConsentResponse/></soap:Body></soap:Envelope>"};
            new GicsSoapTarget(f.url(), HTTP, HttpAuth.none(), T, GicsSoapTarget.Settings.defaults()).deliver(p);
            return f.seen.get(0).body();
        }
    }

    @Test
    @DisplayName("two custodians: two signature elements in the schema position, no patient signature")
    void two() throws Exception {
        Instant t = Instant.parse("2026-12-18T10:00:00Z");
        String x = send(payload(List.of(
                new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", t),
                new DeliveryPayload.GuardianSignature(2, "Hans & Muster", "R1ZZ", t))));
        int[] order = {
                x.indexOf("<moduleStates>"), x.indexOf("<patientSignatureIsFromGuardian>false"),
                x.indexOf("<signature type=\"parent_1\"><identifier id=\"parent_1_full_name\" value=\"Erika Muster\"/><signatureBase64>R1ZY</signatureBase64><signingDate>2026-12-18T10:00:00Z</signingDate><signingPlace>Klinik Testhausen</signingPlace></signature>"),
                x.indexOf("<signature type=\"parent_2\"><identifier id=\"parent_2_full_name\" value=\"Hans &amp; Muster\"/><signatureBase64>R1ZZ</signatureBase64>"),
                x.indexOf("<templateType>CONSENT")};
        for (int i = 0; i < order.length; i++) {
            assertTrue(order[i] >= 0, "missing element number " + i + " in " + x);
            if (i > 0) assertTrue(order[i] > order[i - 1], "wrong order at element " + i);
        }
        assertFalse(x.contains("<patientSignatureBase64>"), "the child did not sign");
        assertFalse(x.contains("<patientSigningDate>"));
        assertFalse(x.contains("physicianId") || x.contains("physicianSignatureBase64"), "gICS ignores the old physician fields next to signature elements");
        int doc = x.indexOf("<signature type=\"physician\"><signatureBase64>RE9D</signatureBase64><signingDate>2026-12-18T10:05:00Z</signingDate><signingPlace>Klinik Testhausen</signingPlace></signature>");
        assertTrue(doc > x.indexOf("parent_2_full_name") && doc < x.indexOf("<templateType>"), "the physician follows the parents: " + x);
        assertTrue(javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new java.io.ByteArrayInputStream(x.getBytes(StandardCharsets.UTF_8))) != null, "well-formed XML");
    }

    @Test
    @DisplayName("one custodian: only parent_1")
    void one() throws Exception {
        String x = send(payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", null))));
        assertTrue(x.contains("<signature type=\"parent_1\">"));
        assertFalse(x.contains("parent_2"));
        assertTrue(x.contains("<signingDate>2026-12-18T10:00:00Z</signingDate>"), "falls back to the signing time of the consent");
    }

    @Test
    @DisplayName("a patient signature: nothing changes (no signature elements, patient fields as before)")
    void patient() throws Exception {
        String x = send(payload(List.of()));
        assertFalse(x.contains("<signature "));
        assertTrue(x.contains("<patientSigningDate>"));
        assertTrue(x.contains("<patientSignatureBase64>UElH"));
    }

    @Test
    @DisplayName("a configured physician identifier carries the name of the doctor")
    void physicianIdentifier() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, "<soap:Envelope><soap:Body><ns2:addConsentResponse/></soap:Body></soap:Envelope>"};
            GicsSoapTarget.Settings d = GicsSoapTarget.Settings.defaults();
            GicsSoapTarget.Settings st = new GicsSoapTarget.Settings(d.servicePath(), d.signerIdType(), d.signerIdStripPrefix(), d.signingPlace(), d.templateType(),
                    d.qualityControlType(), d.qualityControlInspector(), d.textModuleState(), d.unansweredState(), d.alreadyExistsPattern(), "physician_id");
            new GicsSoapTarget(f.url(), HTTP, HttpAuth.none(), T, st).deliver(payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", null))));
            assertTrue(f.seen.get(0).body().contains("<signature type=\"physician\"><identifier id=\"physician_id\" value=\"Dr. Anna Beispiel, Ärztin\"/>"), f.seen.get(0).body());
        }
    }
}
