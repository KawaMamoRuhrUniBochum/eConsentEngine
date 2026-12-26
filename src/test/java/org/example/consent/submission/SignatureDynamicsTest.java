package org.example.consent.submission;

import org.example.app.store.jdbc.JdbcJsonAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Recording how a signature is written: the policy from the properties, the summary and the stored JSON. No database, no browser. */
class SignatureDynamicsTest {

    /** [x, y, t, pressure, tiltX, tiltY, twist, contactWidth, contactHeight] */
    private static double[] pt(double x, double t, double pressure, double tilt) { return new double[]{x, 0.5, t, pressure, tilt, tilt, 0, 0, 0}; }

    private static SignatureDynamics pen(double... pressures) {
        SignatureDynamics d = new SignatureDynamics();
        d.setPointerType("pen");
        List<double[]> s = new ArrayList<>();
        for (int i = 0; i < pressures.length; i++) s.add(pt(0.1 + i * 0.1, i * 20.0, pressures[i], 30 + i));
        d.setStrokes(new ArrayList<>(List.of(s)));
        Map<String, String> dev = new LinkedHashMap<>();
        dev.put("userAgent", "TestBrowser/1.0");
        dev.put("platform", "Android");
        dev.put("padSerial", "SHOULD-GO");
        dev.put("secret", "SHOULD-GO");
        d.setDevice(dev);
        return d;
    }

    private static TabletSubmission with(SignatureDynamics d) {
        TabletSubmission s = new TabletSubmission();
        SignaturePayload p = new SignaturePayload();
        p.setSignerName("Max Mustermann");
        p.setFormat("image/png");
        p.setImageBase64("AAAA");
        p.setDynamics(d);
        s.setSignature(p);
        return s;
    }

    private static SignatureDynamicsPolicy on(String source, SignatureDynamicsPolicy.Capture c) {
        return new SignatureDynamicsPolicy(true, 100, "Hinweis", source, c);
    }

    @Test
    @DisplayName("off (the default): the data is thrown away before anything is stored")
    void offDropsEverything() {
        TabletSubmission s = with(pen(0.2, 0.5, 0.9));
        SignatureDynamicsPolicy.off().apply(s);
        assertNull(s.getSignature().getDynamics());
    }

    @Test
    @DisplayName("on: the summary is computed on the server and what the client claims is ignored")
    void summaryIsRecomputed() {
        SignatureDynamics d = pen(0.2, 0.5, 0.9);
        d.setPressureAvailable(false);
        d.setStrokeCount(99);
        d.setPointCount(12345);
        TabletSubmission s = with(d);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(s);
        SignatureDynamics out = s.getSignature().getDynamics();
        assertEquals(1, out.getStrokeCount());
        assertEquals(3, out.getPointCount());
        assertEquals(40L, out.getDurationMs());
        assertTrue(out.isPressureAvailable());
        assertEquals(0.9, out.getPressureMax());
        assertTrue(out.isTiltAvailable());
        assertTrue(out.getSamplesPerSecond() > 0);
        assertTrue(out.summaryText().contains("Stift"), out.summaryText());
        assertTrue(out.summaryText().contains("Druck erfasst"), out.summaryText());
    }

    @Test
    @DisplayName("a finger reports the same pressure everywhere: that is not counted as pressure")
    void constantPressureIsNotPressure() {
        SignatureDynamics d = pen(0.5, 0.5, 0.5);
        d.setPointerType("touch");
        TabletSubmission s = with(d);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(s);
        assertFalse(s.getSignature().getDynamics().isPressureAvailable());
        assertNull(s.getSignature().getDynamics().getPressureMean());
    }

    @Test
    @DisplayName("each group that is switched off in the properties is removed on the server")
    void groupsSwitchedOff() {
        TabletSubmission s = with(pen(0.2, 0.5, 0.9));
        on("auto", new SignatureDynamicsPolicy.Capture(false, false, true, true, false, true)).apply(s);
        SignatureDynamics out = s.getSignature().getDynamics();
        assertFalse(out.isPressureAvailable());
        assertFalse(out.isTiltAvailable());
        assertTrue(out.getDevice().isEmpty(), "device info off");
        for (double[] p : out.getStrokes().get(0)) { assertEquals(0.0, p[3]); assertEquals(0.0, p[4]); assertEquals(0.0, p[5]); }
        assertEquals(3, out.getPointCount(), "position and time stay");
    }

    @Test
    @DisplayName("device info: only known keys, pad keys only for a pad")
    void deviceKeys() {
        TabletSubmission s = with(pen(0.2, 0.5));
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(s);
        Map<String, String> dev = s.getSignature().getDynamics().getDevice();
        assertEquals("TestBrowser/1.0", dev.get("userAgent"));
        assertFalse(dev.containsKey("secret"));
        assertFalse(dev.containsKey("padSerial"), "a pen on the tablet has no pad serial");

        SignatureDynamics pad = pen(0.2, 0.5, 0.7);
        pad.setSource(SignatureDynamics.PAD);
        pad.getDevice().put("padVendor", "Wacom");
        pad.getDevice().put("padModel", "STU-540");
        TabletSubmission s2 = with(pad);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(s2);
        SignatureDynamics out = s2.getSignature().getDynamics();
        assertEquals("STU-540", out.getDevice().get("padModel"));
        assertEquals("SHOULD-GO", out.getDevice().get("padSerial"), "a pad reports its serial");
        assertTrue(out.summaryText().contains("Unterschriftenpad"), out.summaryText());
        assertTrue(out.summaryText().contains("Wacom STU-540"), out.summaryText());
    }

    @Test
    @DisplayName("source pointer refuses pad data and source pad refuses pen data; auto takes both")
    void sources() {
        SignatureDynamics pad = pen(0.2, 0.5);
        pad.setSource(SignatureDynamics.PAD);
        TabletSubmission a = with(pad);
        on("pointer", SignatureDynamicsPolicy.Capture.all()).apply(a);
        assertNull(a.getSignature().getDynamics());

        TabletSubmission b = with(pen(0.2, 0.5));
        on("pad", SignatureDynamicsPolicy.Capture.all()).apply(b);
        assertNull(b.getSignature().getDynamics());

        TabletSubmission c = with(pen(0.2, 0.5)), d = with(pad);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(c);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(d);
        assertNotNull(c.getSignature().getDynamics());
        assertNotNull(d.getSignature().getDynamics());
    }

    @Test
    @DisplayName("too many points, a point with the wrong length, NaN, an unknown pointer type: dropped, the signature itself stays")
    void invalidData() {
        SignatureDynamicsPolicy p = new SignatureDynamicsPolicy(true, 5, "", "auto", SignatureDynamicsPolicy.Capture.all());
        TabletSubmission many = with(pen(0.1, 0.2, 0.3, 0.4, 0.5, 0.6));
        p.apply(many);
        assertNull(many.getSignature().getDynamics());
        assertEquals("AAAA", many.getSignature().getImageBase64());

        SignatureDynamics shortPoint = pen(0.1, 0.2);
        shortPoint.getStrokes().get(0).set(0, new double[]{0.1, 0.1, 0, 0.5, 0, 0});
        TabletSubmission s2 = with(shortPoint);
        p.apply(s2);
        assertNull(s2.getSignature().getDynamics());

        SignatureDynamics nan = pen(0.1, 0.2);
        nan.getStrokes().get(0).get(0)[0] = Double.NaN;
        TabletSubmission s3 = with(nan);
        p.apply(s3);
        assertNull(s3.getSignature().getDynamics());

        SignatureDynamics unknown = pen(0.1, 0.2);
        unknown.setPointerType("laser");
        TabletSubmission s4 = with(unknown);
        p.apply(s4);
        assertNull(s4.getSignature().getDynamics());

        TabletSubmission empty = with(new SignatureDynamics());
        p.apply(empty);
        assertNull(empty.getSignature().getDynamics());
    }

    @Test
    @DisplayName("the hash of the strokes is stable and changes with the data")
    void hash() {
        SignatureDynamics a = pen(0.2, 0.5, 0.9), b = pen(0.2, 0.5, 0.9), c = pen(0.2, 0.5, 0.91);
        assertEquals(a.strokesSha256(), b.strokesSha256());
        assertNotEquals(a.strokesSha256(), c.strokesSha256());
        assertEquals(64, a.strokesSha256().length());
    }

    @Test
    @DisplayName("stored JSON: the data survives writing and reading, for both signatures")
    void jsonRoundTrip() throws Exception {
        TabletSubmission s = with(pen(0.2, 0.5, 0.9));
        SignaturePayload second = new SignaturePayload();
        second.setSignerName("Erika Mustermann");
        second.setFormat("image/png");
        second.setImageBase64("BBBB");
        SignatureDynamics pad = pen(0.3, 0.6);
        pad.setSource(SignatureDynamics.PAD);
        second.setDynamics(pad);
        s.setSecondSignature(second);
        on("auto", SignatureDynamicsPolicy.Capture.all()).apply(s);
        String hash = s.getSignature().getDynamics().strokesSha256();

        TabletSubmission back = JdbcJsonAccess.submissionOf(JdbcJsonAccess.submissionJson(s));
        SignatureDynamics d = back.getSignature().getDynamics();
        assertNotNull(d);
        assertEquals(hash, d.strokesSha256(), "same strokes, same hash");
        assertEquals("pen", d.getPointerType());
        assertEquals("TestBrowser/1.0", d.getDevice().get("userAgent"));
        assertTrue(d.isPressureAvailable());
        assertEquals(SignatureDynamics.PAD, back.getSecondSignature().getDynamics().getSource());
    }

    @Test
    @DisplayName("a submission without dynamics still reads back (data written before this feature)")
    void oldJson() throws Exception {
        TabletSubmission s = with(null);
        TabletSubmission back = JdbcJsonAccess.submissionOf(JdbcJsonAccess.submissionJson(s));
        assertNull(back.getSignature().getDynamics());
        assertEquals("AAAA", back.getSignature().getImageBase64());
    }
}
