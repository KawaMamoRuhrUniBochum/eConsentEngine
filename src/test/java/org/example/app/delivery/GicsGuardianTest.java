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

@DisplayName("gICS: legal representatives sign as the configured gICS signatories")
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

    private static GicsSoapTarget.Settings settings(String physician, String types, String ids) {
        GicsSoapTarget.Settings d = GicsSoapTarget.Settings.defaults();
        return new GicsSoapTarget.Settings(d.servicePath(), d.signerIdType(), d.signerIdStripPrefix(), d.signingPlace(), d.templateType(),
                d.qualityControlType(), d.qualityControlInspector(), d.textModuleState(), d.unansweredState(), d.alreadyExistsPattern(), physician, types, ids);
    }

    private static String send(DeliveryPayload p, GicsSoapTarget.Settings st) throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, "<soap:Envelope><soap:Body><ns2:addConsentResponse/></soap:Body></soap:Envelope>"};
            new GicsSoapTarget(f.url(), HTTP, HttpAuth.none(), T, st).deliver(p);
            return f.seen.get(0).body();
        }
    }

    private static DeliveryPayload two() {
        Instant t = Instant.parse("2026-12-18T10:00:00Z");
        return payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", t),
                new DeliveryPayload.GuardianSignature(2, "Hans & Muster", "R1ZZ", t)));
    }

    @Test
    @DisplayName("default: the form of the domain offers one guardian, so the first custodian signs as guardian; the second is named in the identifier")
    void defaultGuardian() throws Exception {
        String x = send(two(), settings("", "guardian", "guardian_name"));
        int[] order = {
                x.indexOf("<moduleStates>"), x.indexOf("<patientSignatureIsFromGuardian>false"),
                x.indexOf("<signature type=\"guardian\"><identifier id=\"guardian_name\" value=\"Erika Muster; Hans &amp; Muster\"/><signatureBase64>R1ZY</signatureBase64><signingDate>2026-12-18T10:00:00Z</signingDate><signingPlace>Klinik Testhausen</signingPlace></signature>"),
                x.indexOf("<signature type=\"physician\"><signatureBase64>RE9D</signatureBase64><signingDate>2026-12-18T10:05:00Z</signingDate><signingPlace>Klinik Testhausen</signingPlace></signature>"),
                x.indexOf("<templateType>CONSENT")};
        for (int i = 0; i < order.length; i++) {
            assertTrue(order[i] >= 0, "missing element number " + i + " in " + x);
            if (i > 0) assertTrue(order[i] > order[i - 1], "wrong order at element " + i);
        }
        assertFalse(x.contains("R1ZZ"), "only one guardian slot");
        assertFalse(x.contains("parent_"));
        assertFalse(x.contains("<patientSignatureBase64>"), "the child did not sign");
        assertFalse(x.contains("<patientSigningDate>"));
        assertFalse(x.contains("physicianId") || x.contains("physicianSignatureBase64"), "gICS ignores the old physician fields next to signature elements");
        assertTrue(javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new java.io.ByteArrayInputStream(x.getBytes(StandardCharsets.UTF_8))) != null, "well-formed XML");
    }

    @Test
    @DisplayName("without a configured identifier no identifier is sent")
    void noIdentifier() throws Exception {
        String x = send(two(), GicsSoapTarget.Settings.defaults());
        assertTrue(x.contains("<signature type=\"guardian\"><signatureBase64>R1ZY</signatureBase64>"), x);
        assertFalse(x.contains("<identifier"));
    }

    @Test
    @DisplayName("a domain that offers parent_1 and parent_2: each custodian signs in its own element")
    void parents() throws Exception {
        String x = send(two(), settings("", "parent_1, parent_2", "p1_name,p2_name"));
        assertTrue(x.contains("<signature type=\"parent_1\"><identifier id=\"p1_name\" value=\"Erika Muster\"/><signatureBase64>R1ZY</signatureBase64>"), x);
        assertTrue(x.contains("<signature type=\"parent_2\"><identifier id=\"p2_name\" value=\"Hans &amp; Muster\"/><signatureBase64>R1ZZ</signatureBase64>"), x);
        assertFalse(x.contains("type=\"guardian\""));
    }

    @Test
    @DisplayName("one custodian: one guardian element, the consent time is the fallback signing time")
    void one() throws Exception {
        String x = send(payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", null))));
        assertTrue(x.contains("<signature type=\"guardian\">"));
        assertEquals(1, x.split("<signature type=\"guardian\"", -1).length - 1);
        assertTrue(x.contains("<signingDate>2026-12-18T10:00:00Z</signingDate>"));
    }

    @Test
    @DisplayName("the signed PDF goes along as scan for custodian consents, at the end of the consent")
    void scan() throws Exception {
        String x = send(two(), settings("", "guardian", ""));
        String b64 = java.util.Base64.getEncoder().encodeToString(new byte[]{'%', 'P'});
        int i = x.indexOf("<scans><base64>" + b64 + "</base64><fileName>Einwilligung-c-1.pdf</fileName><fileType>application/pdf</fileType></scans></consent>");
        assertTrue(i > x.indexOf("<templateType>"), x);
    }

    @Test
    @DisplayName("no scan for a patient consent by default, scan=always adds it, scan=never removes it")
    void scanModes() throws Exception {
        assertFalse(send(payload(List.of())).contains("<scans>"));
        GicsSoapTarget.Settings d = GicsSoapTarget.Settings.defaults();
        GicsSoapTarget.Settings always = new GicsSoapTarget.Settings(d.servicePath(), d.signerIdType(), d.signerIdStripPrefix(), d.signingPlace(), d.templateType(),
                d.qualityControlType(), d.qualityControlInspector(), d.textModuleState(), d.unansweredState(), d.alreadyExistsPattern(), "", "guardian", "", "always");
        assertTrue(send(payload(List.of()), always).contains("<scans>"));
        GicsSoapTarget.Settings never = new GicsSoapTarget.Settings(d.servicePath(), d.signerIdType(), d.signerIdStripPrefix(), d.signingPlace(), d.templateType(),
                d.qualityControlType(), d.qualityControlInspector(), d.textModuleState(), d.unansweredState(), d.alreadyExistsPattern(), "", "guardian", "", "never");
        assertFalse(send(two(), never).contains("<scans>"));
    }

    private static DeliveryPayload withFreeTexts(DeliveryPayload p, List<DeliveryPayload.FreeTextDef> defs) {
        return new DeliveryPayload(p.consentId(), p.templateKey(), p.patientRef(), p.patientName(), p.institutionName(), p.consentJson(), p.signedAt(),
                p.answers(), p.patientSignatureBase64(), p.patientSignerName(), p.countersignerName(), p.countersignerFunction(), p.countersignedAt(),
                p.countersignatureBase64(), p.pdf(), p.pdfSha256(), p.pdfSealed(), p.modules(), p.revokesConsentId(), p.revokedConsentJson(),
                p.revokedSignedAt(), p.withdrawnModules(), p.modulePolicies(), p.guardians(), defs);
    }

    @Test
    @DisplayName("custom fields of the template: name, place and date of each custodian")
    void freeTexts() throws Exception {
        String f = "dd.MM.yyyy";
        String x = send(withFreeTexts(two(), List.of(
                new DeliveryPayload.FreeTextDef("Name Sorgeberechtigter1", "STRING", f),
                new DeliveryPayload.FreeTextDef("Ort Unterschrift Sorgeberechtigter1", "STRING", f),
                new DeliveryPayload.FreeTextDef("Datum Unterschrift Sorgeberechtigter1", "DATE", f),
                new DeliveryPayload.FreeTextDef("Name Sorgeberechtigter2", "STRING", f),
                new DeliveryPayload.FreeTextDef("Ort Unterschrift Sorgeberechtigter2", "STRING", f),
                new DeliveryPayload.FreeTextDef("Datum Unterschrift Sorgeberechtigter2", "DATE", f),
                new DeliveryPayload.FreeTextDef("Anderes Feld", "STRING", f))));
        assertTrue(x.contains("<freeTextVals><freeTextDefName>Name Sorgeberechtigter1</freeTextDefName><value>Erika Muster</value></freeTextVals>"), x);
        assertTrue(x.contains("<freeTextDefName>Ort Unterschrift Sorgeberechtigter1</freeTextDefName><value>Klinik Testhausen</value>"));
        assertTrue(x.contains("<freeTextDefName>Datum Unterschrift Sorgeberechtigter1</freeTextDefName><value>18.12.2026</value>"));
        assertTrue(x.contains("<freeTextDefName>Name Sorgeberechtigter2</freeTextDefName><value>Hans &amp; Muster</value>"));
        assertTrue(x.contains("<freeTextDefName>Datum Unterschrift Sorgeberechtigter2</freeTextDefName><value>18.12.2026</value>"));
        assertFalse(x.contains("Anderes Feld"));
        assertTrue(x.indexOf("<freeTextVals>") > x.indexOf("<validFromDate>") && x.indexOf("<freeTextVals>") < x.indexOf("<scans>"), "position in consentDTO");
    }

    @Test
    @DisplayName("one custodian: no fields for the second one; no template fields: none sent")
    void freeTextsOne() throws Exception {
        String f = "dd.MM.yyyy";
        String x = send(withFreeTexts(payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", null))), List.of(
                new DeliveryPayload.FreeTextDef("Name Sorgeberechtigter1", "STRING", f), new DeliveryPayload.FreeTextDef("Name Sorgeberechtigter2", "STRING", f))));
        assertTrue(x.contains("Name Sorgeberechtigter1") && !x.contains("Name Sorgeberechtigter2"), x);
        assertFalse(send(two()).contains("<freeTextVals>"));
    }

    @Test
    @DisplayName("the template reader finds the custom fields in the order of the template")
    void reader() {
        String json = "{\"templatesConsentTemplate\":[{\"domainName\":\"MII\",\"name\":\"T\",\"version\":\"1\",\"freetextConsentTemplateFreeText\":["
                + "{\"Name\":\"B\",\"type\":\"DATE\",\"converterString\":\"dd.MM.yyyy\",\"position\":1},{\"Name\":\"A\",\"type\":\"STRING\",\"position\":0}]}]}";
        List<DeliveryPayload.FreeTextDef> d = TemplateModules.freeTexts(json, "MII;T;1");
        assertEquals(2, d.size());
        assertEquals("A", d.get(0).name());
        assertEquals("B", d.get(1).name());
        assertEquals("DATE", d.get(1).type());
        assertTrue(TemplateModules.freeTexts(json, "MII;X;1").isEmpty());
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
        String x = send(payload(List.of(new DeliveryPayload.GuardianSignature(1, "Erika Muster", "R1ZY", null))), settings("physician_id", "guardian", ""));
        assertTrue(x.contains("<signature type=\"physician\"><identifier id=\"physician_id\" value=\"Dr. Anna Beispiel, Ärztin\"/>"), x);
    }
}
