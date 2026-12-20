package org.example.app.patient;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PatientLookupTest {
    static PatientSettings settings(int port, Charset cs, int timeoutSec, String idType) {
        return new PatientSettings("127.0.0.1", port, false, Duration.ofSeconds(timeoutSec), cs, "ECONSENT", "KLINIKUM", "MIRTH", "KIS", "@PV1.19", idType, 20, "Patient/");
    }
    static final PatientSettings S = settings(1, StandardCharsets.UTF_8, 2, "");
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 20, 14, 30, 5);

    static final String RSP = "MSH|^~\\&|MIRTH|KIS|ECONSENT|KLINIKUM|20261220143006||RSP^K22^RSP_K21|R1|P|2.5\r"
            + "MSA|AA|Q1\rQAK|Q1|OK|IHE PDQ Query|2\rQPD|IHE PDQ Query|Q1|@PID.5.1.1^M\\S\\ller\r"
            + "PID|1||4711^^^KLINIKUM^PI~99^^^NHS^NH||Müller^Anna^Maria||19800229|F|||||||||||12345\r"
            + "PV1|1|I|||||||||||||||||V0001\r"
            + "PID|2||4712^^^KLINIKUM^PI||O\\T\\Brien^Sean||19800229|M\r"
            + "PID|3||||Ohne^Id||19800229|M\r";

    // ---------------------------------------------------------------- codec
    @Test void escapeRoundTrip() {
        String raw = "a|b^c~d\\e&f";
        assertEquals("a\\F\\b\\S\\c\\R\\d\\E\\e\\T\\f", Hl7.escape(raw));
        assertEquals(raw, Hl7.unescape(Hl7.escape(raw)));
        assertEquals("", Hl7.escape(null));
        assertEquals("ab", Hl7.escape("a\rb\n"));
    }

    @Test void queryByCaseNumber() {
        String m = Hl7.buildQuery(new PatientQuery("V0001", null, null, null), S, "M1", NOW);
        assertEquals("MSH|^~\\&|ECONSENT|KLINIKUM|MIRTH|KIS|20261220143005||QBP^Q22^QBP_Q21|M1|P|2.5\r"
                + "QPD|IHE PDQ Query|M1|@PV1.19^V0001\rRCP|I|20^RD\r", m);
    }

    @Test void queryByNameAndBirthDate() {
        String m = Hl7.buildQuery(new PatientQuery(null, "O|Brien", "Sean", LocalDate.of(1980, 2, 29)), S, "M2", NOW);
        assertTrue(m.contains("QPD|IHE PDQ Query|M2|@PID.5.1.1^O\\F\\Brien~@PID.5.2^Sean~@PID.7^19800229\r"), m);
        String noGiven = Hl7.buildQuery(new PatientQuery(null, "Müller", null, LocalDate.of(1980, 2, 29)), S, "M3", NOW);
        assertTrue(noGiven.contains("@PID.5.1.1^Müller~@PID.7^19800229"), noGiven);
    }

    @Test void caseNumberFieldIsConfigurable() {
        PatientSettings s = new PatientSettings("h", 1, false, Duration.ofSeconds(1), StandardCharsets.UTF_8, "A", "B", "C", "D", "PID.18", "", 5, "");
        assertEquals("@PID.18", s.caseNumberQueryField());
        assertTrue(Hl7.buildQuery(new PatientQuery("X1", null, null, null), s, "M", NOW).contains("@PID.18^X1"));
    }

    @Test void parsesPatients() {
        Hl7.Parsed p = Hl7.parseResponse(RSP, S);
        assertEquals(2, p.patients().size(), "the PID without an identifier is dropped");
        PatientRecord a = p.patients().get(0);
        assertEquals("4711", a.patientId());
        assertEquals("Müller", a.familyName());
        assertEquals("Anna", a.givenName());
        assertEquals(LocalDate.of(1980, 2, 29), a.birthDate());
        assertEquals("F", a.sex());
        assertEquals("V0001", a.caseNumber(), "PV1-19 wins over PID-18");
        assertEquals("Müller, Anna", a.displayName());
        PatientRecord b = p.patients().get(1);
        assertEquals("O&Brien", b.familyName(), "an escaped & stays a character of the name");
        assertNull(b.caseNumber());
        assertFalse(p.truncated());
    }

    @Test void caseNumberFallsBackToPid18() {
        String m = "MSH|^~\\&|M|K|E|K|2026||RSP^K22|1|P|2.5\rPID|1||5^^^X^PI||A^B||20000101|M||||||||||77^^^X\r";
        assertEquals("77", Hl7.parseResponse(m, S).patients().get(0).caseNumber());
    }

    @Test void identifierTypeSelectsTheId() {
        PatientSettings nh = settings(1, StandardCharsets.UTF_8, 2, "NH");
        assertEquals("99", Hl7.parseResponse(RSP, nh).patients().get(0).patientId());
        assertEquals(1, Hl7.parseResponse(RSP, nh).patients().size(), "patients without that identifier type are dropped");
    }

    @Test void truncatesAtTheConfiguredLimit() {
        PatientSettings two = new PatientSettings("h", 1, false, Duration.ofSeconds(1), StandardCharsets.UTF_8, "A", "B", "C", "D", "", "", 1, "");
        Hl7.Parsed p = Hl7.parseResponse(RSP, two);
        assertEquals(1, p.patients().size());
        assertTrue(p.truncated());
    }

    @Test void noMatchIsAnEmptyList() {
        String m = "MSH|^~\\&|M|K|E|K|2026||RSP^K22|1|P|2.5\rMSA|AA|Q1\rQAK|Q1|NF|IHE PDQ Query|0\r";
        assertTrue(Hl7.parseResponse(m, S).patients().isEmpty());
    }

    @Test void errorsAreReportedWithoutPatientData() {
        PatientLookupException e = assertThrows(PatientLookupException.class,
                () -> Hl7.parseResponse("MSH|^~\\&|M|K|E|K|2026||ACK|1|P|2.5\rMSA|AE|Q1|Unknown field\r", S));
        assertTrue(e.getMessage().contains("AE") && e.getMessage().contains("Unknown field"), e.getMessage());
        PatientLookupException e2 = assertThrows(PatientLookupException.class,
                () -> Hl7.parseResponse("MSH|^~\\&|M|K|E|K|2026||ACK|1|P|2.5\rMSA|AA|Q1\rERR||PID^1|207^Application internal error^HL70357\r", S));
        assertTrue(e2.getMessage().contains("Application internal error"), e2.getMessage());
        assertThrows(PatientLookupException.class, () -> Hl7.parseResponse("MSH|^~\\&|M|K|E|K|2026||RSP|1|P|2.5\rQAK|Q|AE\r", S));
        assertThrows(PatientLookupException.class, () -> Hl7.parseResponse("", S));
        assertThrows(PatientLookupException.class, () -> Hl7.parseResponse("hello", S));
    }

    @Test void controlCharactersInErrorTextAreRemoved() {
        PatientLookupException e = assertThrows(PatientLookupException.class,
                () -> Hl7.parseResponse("MSH|^~\\&|M|K|E|K|2026||ACK|1|P|2.5\rMSA|AR|Q1|bad\u0007\u001bthing\r", S));
        assertFalse(e.getMessage().contains("\u0007") || e.getMessage().contains("\u001b"));
    }

    @Test void queryRules() {
        assertThrows(IllegalArgumentException.class, () -> new PatientQuery(null, null, null, null).check());
        assertThrows(IllegalArgumentException.class, () -> new PatientQuery(null, "Müller", null, null).check());
        assertThrows(IllegalArgumentException.class, () -> new PatientQuery(null, null, null, LocalDate.of(1980, 1, 1)).check());
        assertThrows(IllegalArgumentException.class, () -> new PatientQuery(null, "M", null, LocalDate.of(2999, 1, 1)).check());
        assertThrows(IllegalArgumentException.class, () -> new PatientQuery("x".repeat(41), null, null, null).check());
        new PatientQuery("  V1 ", null, null, null).check();
        assertEquals("V1", new PatientQuery("  V1 ", null, null, null).caseNumber());
        assertNull(new PatientQuery("   ", "Müller", " ", LocalDate.of(1980, 1, 1)).caseNumber());
        new PatientQuery(null, "Müller", null, LocalDate.of(1980, 1, 1)).check();
    }

    // ---------------------------------------------------------------- MLLP against a fake Mirth
    /** A one-shot MLLP server. reply == null: never answers. */
    static final class FakeMirth implements AutoCloseable {
        final ServerSocket server;
        final AtomicReference<String> received = new AtomicReference<>();
        final Thread thread;
        FakeMirth(Charset cs, String reply, boolean closeWithoutAnswer) throws Exception {
            server = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                try (Socket c = server.accept()) {
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    int prev = -1, x;
                    boolean started = false;
                    while ((x = in.read()) >= 0) {
                        if (!started) { started = x == 0x0B; continue; }
                        if (prev == 0x1C && x == 0x0D) break;
                        b.write(x); prev = x;
                    }
                    byte[] all = b.toByteArray();
                    received.set(new String(all, 0, Math.max(0, all.length - 1), cs));
                    if (closeWithoutAnswer) return;
                    if (reply == null) { Thread.sleep(3000); return; }
                    OutputStream out = c.getOutputStream();
                    out.write(0x0B); out.write(reply.getBytes(cs)); out.write(0x1C); out.write(0x0D); out.flush();
                } catch (Exception ignored) { }
            });
            thread.setDaemon(true);
            thread.start();
        }
        int port() { return server.getLocalPort(); }
        @Override public void close() throws Exception { server.close(); }
    }

    static MllpPatientLookup lookup(int port, Charset cs, int timeout) {
        return new MllpPatientLookup(settings(port, cs, timeout, ""), Clock.fixed(Instant.parse("2026-12-20T13:30:05Z"), ZoneOffset.UTC), () -> "MSG1");
    }

    @Test void searchesOverMllp() throws Exception {
        try (FakeMirth mirth = new FakeMirth(StandardCharsets.UTF_8, RSP, false)) {
            List<PatientRecord> r = lookup(mirth.port(), StandardCharsets.UTF_8, 3).search(new PatientQuery(null, "Müller", "Anna", LocalDate.of(1980, 2, 29)));
            assertEquals(2, r.size());
            assertEquals("Müller", r.get(0).familyName());
            mirth.thread.join(2000);
            String sent = mirth.received.get();
            assertTrue(sent.startsWith("MSH|^~\\&|ECONSENT|KLINIKUM|MIRTH|KIS|20261220133005||QBP^Q22"), sent);
            assertTrue(sent.contains("@PID.5.1.1^Müller~@PID.5.2^Anna~@PID.7^19800229"), sent);
        }
    }

    @Test void usesTheConfiguredCharacterSet() throws Exception {
        try (FakeMirth mirth = new FakeMirth(StandardCharsets.ISO_8859_1, RSP, false)) {
            List<PatientRecord> r = lookup(mirth.port(), StandardCharsets.ISO_8859_1, 3).search(new PatientQuery("V0001", null, null, null));
            assertEquals("Müller", r.get(0).familyName());
            mirth.thread.join(2000);
            assertTrue(mirth.received.get().contains("@PV1.19^V0001"));
        }
    }

    @Test void timeoutBecomesAReadableError() throws Exception {
        try (FakeMirth mirth = new FakeMirth(StandardCharsets.UTF_8, null, false)) {
            PatientLookupException e = assertThrows(PatientLookupException.class,
                    () -> lookup(mirth.port(), StandardCharsets.UTF_8, 1).search(new PatientQuery("V1", null, null, null)));
            assertTrue(e.getMessage().contains("did not answer"), e.getMessage());
        }
    }

    @Test void closedConnectionIsAnError() throws Exception {
        try (FakeMirth mirth = new FakeMirth(StandardCharsets.UTF_8, "", true)) {
            PatientLookupException e = assertThrows(PatientLookupException.class,
                    () -> lookup(mirth.port(), StandardCharsets.UTF_8, 2).search(new PatientQuery("V1", null, null, null)));
            assertTrue(e.getMessage().contains("closed the connection"), e.getMessage());
        }
    }

    @Test void unreachableServerIsAnError() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        PatientLookupException e = assertThrows(PatientLookupException.class,
                () -> lookup(port, StandardCharsets.UTF_8, 1).search(new PatientQuery("V1", null, null, null)));
        assertTrue(e.getMessage().contains("cannot be reached"), e.getMessage());
        assertFalse(e.getMessage().contains("V1"), "no patient data in the message");
    }

    @Test void refusalFromTheSystemIsReported() throws Exception {
        try (FakeMirth mirth = new FakeMirth(StandardCharsets.UTF_8, "MSH|^~\\&|M|K|E|K|2026||ACK|1|P|2.5\rMSA|AR|MSG1|not allowed\r", false)) {
            PatientLookupException e = assertThrows(PatientLookupException.class,
                    () -> lookup(mirth.port(), StandardCharsets.UTF_8, 2).search(new PatientQuery("V1", null, null, null)));
            assertTrue(e.getMessage().contains("not allowed"), e.getMessage());
        }
    }

    @Test void badQueryIsRefusedBeforeAnythingIsSent() {
        assertThrows(IllegalArgumentException.class, () -> lookup(1, StandardCharsets.UTF_8, 1).search(new PatientQuery(null, "Müller", null, null)));
    }

    // ---------------------------------------------------------------- service
    @Test void serviceBuildsPatientReferences() {
        PatientLookup fake = new PatientLookup() {
            public List<PatientRecord> search(PatientQuery q) {
                return List.of(new PatientRecord("4711", "V1", "Müller", "Anna", LocalDate.of(1980, 2, 29), "F"),
                        new PatientRecord("4712", null, "Müller", "Berta", null, null));
            }
            public String describe() { return "fake"; }
        };
        PatientLookupService s = new PatientLookupService(fake, "Patient/", 1);
        assertTrue(s.enabled());
        PatientLookupService.Result r = s.search(new PatientQuery("V1", null, null, null));
        assertEquals(1, r.patients().size());
        assertTrue(r.truncated());
        assertEquals("Patient/4711", r.patients().get(0).patientRef());
        assertEquals("1980-02-29", r.patients().get(0).birthDate());
    }

    @Test void disabledServiceSaysSo() {
        PatientLookupService s = new PatientLookupService(null, "Patient/", 20);
        assertFalse(s.enabled());
        assertEquals("", s.describe());
        assertThrows(PatientLookupException.class, () -> s.search(new PatientQuery("V1", null, null, null)));
    }

    @Test void settingsAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> settings(0, StandardCharsets.UTF_8, 1, ""));
        assertThrows(IllegalArgumentException.class, () -> new PatientSettings("", 1, false, Duration.ofSeconds(1), StandardCharsets.UTF_8, "", "", "", "", "", "", 1, ""));
    }
}
