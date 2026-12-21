package org.example.app.delivery;

import org.example.app.web.ConsentStatusController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Pre-check: what the patient effectively consents to, also after a partial Widerruf")
class EffectiveStateTest {

    private static final Map<String, List<String>> FORM = Map.of(
            "MII;PATDAT;1.0", List.of("MII;MDAT_erheben;1.1", "MII;IDAT_erheben;1.0"),
            "MII;BIOMAT;1.0", List.of("MII;BIOMAT_erheben;1.1"),
            "MII;Intro;1.0", List.of());

    private static String state(List<EffectiveState.Module> l, String name) { return l.stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow().state(); }

    @Test
    @DisplayName("modules follow their policies; versions are ignored; text modules are left out")
    void modules() {
        List<EffectiveState.Module> l = EffectiveState.modules(FORM, Map.of(
                "MII;MDAT_erheben;1.0", "ACCEPTED", "MII;IDAT_erheben;1.0", "ACCEPTED", "MII;BIOMAT_erheben;1.1", "WITHDRAWN"));
        assertEquals(2, l.size());
        assertEquals("ACCEPTED", state(l, "PATDAT"));
        assertEquals("WITHDRAWN", state(l, "BIOMAT"));
    }

    @Test
    @DisplayName("half withdrawn is MIXED, nothing known is NONE, declined is DECLINED")
    void mixed() {
        List<EffectiveState.Module> l = EffectiveState.modules(FORM, Map.of("MII;MDAT_erheben;1.1", "WITHDRAWN", "MII;IDAT_erheben;1.0", "ACCEPTED"));
        assertEquals("MIXED", state(l, "PATDAT"));
        assertEquals("NONE", state(l, "BIOMAT"));
        assertEquals("DECLINED", state(EffectiveState.modules(FORM, Map.of("MII;BIOMAT_erheben;1.1", "DECLINED")), "BIOMAT"));
    }

    @Test
    @DisplayName("the answer: valid, partly withdrawn, withdrawn, and a consent of another form")
    void answers() {
        ExistingConsent consent = new ExistingConsent("VALID", "MII;P;1.7", "2026-12-18T10:00:00Z", "not_checked", Map.of("A", "ACCEPTED"));
        var acc = new EffectiveState.Module("PATDAT", "ACCEPTED");
        var wd = new EffectiveState.Module("BIOMAT", "WITHDRAWN");
        assertEquals("VALID", ConsentStatusController.answer("gics", consent, List.of(acc, new EffectiveState.Module("X", "ACCEPTED"))).state());
        var partly = ConsentStatusController.answer("gics", consent, List.of(acc, wd));
        assertEquals("PARTLY_WITHDRAWN", partly.state());
        assertEquals(1L, partly.accepted());
        assertEquals(1L, partly.withdrawn());
        assertEquals("WITHDRAWN", ConsentStatusController.answer("gics", consent, List.of(wd)).state());
        var other = ConsentStatusController.answer("gics", ExistingConsent.none(), List.of(acc));
        assertEquals("VALID", other.state());
        assertTrue(other.viaOtherForm());
        assertEquals("NONE", ConsentStatusController.answer("gics", ExistingConsent.none(), List.of()).state());
        assertEquals("INVALID", ConsentStatusController.answer("gics", new ExistingConsent("INVALID", null, null, "invalidated", Map.of()), List.of(new EffectiveState.Module("PATDAT", "NONE"))).state());
    }

    @Test
    @DisplayName("the gICS answer of getCurrentPolicyStatesForSignerIds is read, the request only reads")
    void gics() throws Exception {
        try (TargetsTest.Fake f = new TargetsTest.Fake()) {
            f.handler = s -> new Object[]{200, "<S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns2:getCurrentPolicyStatesForSignerIdsResponse xmlns:ns2=\"http://cm2.ttp.ganimed.icmvc.emau.org/\"><return>"
                    + "<signedPolicies><consentKey><consentDate>2026-12-18T10:00:00Z</consentDate></consentKey><policyKey><domainName>MII</domainName><name>MDAT_erheben</name><version>1.1</version></policyKey><status>ACCEPTED</status></signedPolicies>"
                    + "<signedPolicies><policyKey><domainName>MII</domainName><name>BIOMAT_erheben</name><version>1.1</version></policyKey><status>WITHDRAWN</status></signedPolicies>"
                    + "</return></ns2:getCurrentPolicyStatesForSignerIdsResponse></S:Body></S:Envelope>"};
            GicsSoapTarget t = new GicsSoapTarget(f.url(), HttpClient.newHttpClient(), HttpAuth.none(), Duration.ofSeconds(5), GicsSoapTarget.Settings.defaults());
            Map<String, String> m = t.currentPolicyStates("Patient/psn_4711", "MII;Patienteneinwilligung MII;1.7");
            assertEquals("ACCEPTED", m.get("MII;MDAT_erheben;1.1"));
            assertEquals("WITHDRAWN", m.get("MII;BIOMAT_erheben;1.1"));
            String body = f.seen.get(0).body();
            assertTrue(body.contains("<cm2:getCurrentPolicyStatesForSignerIds><domainName>MII</domainName>"));
            assertTrue(body.contains("<id>psn_4711</id>") && body.contains("<ignoreVersionNumber>true</ignoreVersionNumber>"));
            assertFalse(body.contains("addConsent") || body.contains("setQC"));
            f.handler = s -> new Object[]{200, "<S:Envelope xmlns:S=\"http://schemas.xmlsoap.org/soap/envelope/\"><S:Body><ns2:getCurrentPolicyStatesForSignerIdsResponse xmlns:ns2=\"http://cm2.ttp.ganimed.icmvc.emau.org/\"/></S:Body></S:Envelope>"};
            assertTrue(t.currentPolicyStates("Patient/psn_4711", "MII;Patienteneinwilligung MII;1.7").isEmpty());
        }
    }
}
