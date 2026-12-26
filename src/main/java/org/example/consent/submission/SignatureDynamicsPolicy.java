package org.example.consent.submission;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What is recorded of how a signature is written, and what the server does with what a tablet sends. Everything comes from
 * properties (econsent.signature.dynamics.*): off by default; the source (pointer, pad or auto); and which groups of data are kept.
 * The server enforces it: a group that is switched off is removed from what arrives, whatever the tablet sends.
 * Data that is malformed or too large is dropped (the consent stays valid; the data is optional), and the summary is always recomputed.
 */
public final class SignatureDynamicsPolicy {
    public static final int DEFAULT_MAX_POINTS = 20000;
    private static final int MAX_STROKES = 500;
    private static final int MAX_DEVICE_VALUE = 300;
    private static final Set<String> POINTERS = Set.of("pen", "touch", "mouse");
    private static final Set<String> SOURCES = Set.of("pointer", "pad", "auto");
    /** The only device entries that are kept (the pad entries only for a pad). */
    private static final Set<String> DEVICE_KEYS = Set.of("userAgent", "platform", "screen", "pixelRatio", "padWidthPx", "padHeightPx", "timeZone",
            "startedAt", "endedAt", "padVendor", "padModel", "padSerial", "padFirmware", "padResolution", "padPressureLevels", "padSampleRateHz");

    /** Which groups of data are kept. Position and time are always kept when the feature is on. */
    public record Capture(boolean pressure, boolean tilt, boolean twist, boolean contactSize, boolean deviceInfo, boolean coalesced) {
        public static Capture all() { return new Capture(true, true, true, true, true, true); }
    }

    private final boolean enabled;
    private final int maxPoints;
    private final String notice;
    private final String source;
    private final Capture capture;

    public SignatureDynamicsPolicy(boolean enabled, int maxPoints, String notice, String source, Capture capture) {
        this.enabled = enabled;
        this.maxPoints = maxPoints > 0 ? maxPoints : DEFAULT_MAX_POINTS;
        this.notice = notice == null ? "" : notice.trim();
        String src = source == null ? "auto" : source.trim().toLowerCase();
        this.source = SOURCES.contains(src) ? src : "auto";
        this.capture = capture == null ? Capture.all() : capture;
    }

    public SignatureDynamicsPolicy(boolean enabled, int maxPoints, String notice) {
        this(enabled, maxPoints, notice, "auto", Capture.all());
    }

    public static SignatureDynamicsPolicy off() { return new SignatureDynamicsPolicy(false, DEFAULT_MAX_POINTS, "", "auto", Capture.all()); }

    public boolean enabled() { return enabled; }
    public String notice() { return notice; }
    /** "pointer", "pad" or "auto" (a connected pad is used when there is one, otherwise the pen or finger). */
    public String source() { return source; }
    public Capture capture() { return capture; }

    /** Cleans both signatures of the submission in place. */
    public void apply(TabletSubmission s) {
        if (s == null) return;
        clean(s.getSignature());
        clean(s.getSecondSignature());
    }

    private void clean(SignaturePayload p) {
        if (p == null) return;
        SignatureDynamics d = p.getDynamics();
        if (d == null) return;
        if (!enabled || !valid(d)) { p.setDynamics(null); return; }
        boolean pad = SignatureDynamics.PAD.equals(d.getSource());
        d.setSource(pad ? SignatureDynamics.PAD : SignatureDynamics.POINTER);
        // a source that the deployment does not use is not accepted
        if ((pad && source.equals("pointer")) || (!pad && source.equals("pad"))) { p.setDynamics(null); return; }
        for (List<double[]> stroke : d.getStrokes()) {
            for (double[] pt : stroke) {
                if (!capture.pressure()) pt[3] = 0;
                if (!capture.tilt()) { pt[4] = 0; pt[5] = 0; }
                if (!capture.twist()) pt[6] = 0;
                if (!capture.contactSize()) { pt[7] = 0; pt[8] = 0; }
            }
        }
        d.setDevice(cleanDevice(d.getDevice(), pad));
        d.recompute();
    }

    private Map<String, String> cleanDevice(Map<String, String> in, boolean pad) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        if (!capture.deviceInfo() || in == null) return out;
        in.forEach((k, v) -> {
            if (!DEVICE_KEYS.contains(k) || v == null) return;
            if (k.startsWith("pad") && !pad) return;
            out.put(k, v.length() > MAX_DEVICE_VALUE ? v.substring(0, MAX_DEVICE_VALUE) : v);
        });
        return out;
    }

    private boolean valid(SignatureDynamics d) {
        if (d.getPointerType() == null || !POINTERS.contains(d.getPointerType())) return false;
        List<List<double[]>> strokes = d.getStrokes();
        if (strokes == null || strokes.size() > MAX_STROKES) return false;
        if (SignatureDynamics.countPoints(strokes) > maxPoints) return false;
        return d.isWellFormed();
    }
}
