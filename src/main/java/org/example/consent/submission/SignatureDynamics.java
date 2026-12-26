package org.example.consent.submission;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * How a signature was written, as the tablet records it. Biometric data: only kept when the deployment switches it on
 * (see {@link SignatureDynamicsPolicy}), and only the groups it allows.
 *
 * Every point has nine numbers, see {@link #POINT}: x and y as a share of the pad, t in milliseconds since the first touch,
 * pressure 0..1, tilt in degrees, twist (rotation of the pen) in degrees, contact width and height in pixels. A device that does not
 * report a value leaves it at 0.
 *
 * Two sources: "pointer-events" (the browser reports what a pen tablet or a finger does) and "pad" (an external signature pad
 * connected to the tablet, reported by its own driver; it also fills the {@code device} map with vendor, model, serial and so on).
 * The summary fields are always computed again on the server; what the client sends for them is ignored.
 */
public class SignatureDynamics {
    public static final String POINTER = "pointer-events";
    public static final String PAD = "pad";
    /** Meaning of the nine numbers of a point. */
    public static final String[] POINT = {"x", "y", "t", "pressure", "tiltX", "tiltY", "twist", "contactWidth", "contactHeight"};
    public static final int POINT_SIZE = POINT.length;

    private String source = POINTER;
    /** "pen", "touch" or "mouse". */
    private String pointerType;
    private int strokeCount;
    private int pointCount;
    private long durationMs;
    /** Average number of points per second while the pen was down. */
    private double samplesPerSecond;
    private boolean pressureAvailable;
    private Double pressureMean;
    private Double pressureMax;
    private boolean tiltAvailable;
    private boolean twistAvailable;
    private boolean contactSizeAvailable;
    /** Device and environment, as text: userAgent, platform, screen, pixelRatio, padWidthPx, padHeightPx, timeZone, startedAt, endedAt, and for a pad padVendor, padModel, padSerial, padFirmware, padResolution, padPressureLevels, padSampleRateHz. */
    private Map<String, String> device = new LinkedHashMap<>();
    private List<List<double[]>> strokes = new ArrayList<>();

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getPointerType() { return pointerType; }
    public void setPointerType(String pointerType) { this.pointerType = pointerType; }
    public int getStrokeCount() { return strokeCount; }
    public void setStrokeCount(int strokeCount) { this.strokeCount = strokeCount; }
    public int getPointCount() { return pointCount; }
    public void setPointCount(int pointCount) { this.pointCount = pointCount; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public double getSamplesPerSecond() { return samplesPerSecond; }
    public void setSamplesPerSecond(double samplesPerSecond) { this.samplesPerSecond = samplesPerSecond; }
    public boolean isPressureAvailable() { return pressureAvailable; }
    public void setPressureAvailable(boolean pressureAvailable) { this.pressureAvailable = pressureAvailable; }
    public Double getPressureMean() { return pressureMean; }
    public void setPressureMean(Double pressureMean) { this.pressureMean = pressureMean; }
    public Double getPressureMax() { return pressureMax; }
    public void setPressureMax(Double pressureMax) { this.pressureMax = pressureMax; }
    public boolean isTiltAvailable() { return tiltAvailable; }
    public void setTiltAvailable(boolean tiltAvailable) { this.tiltAvailable = tiltAvailable; }
    public boolean isTwistAvailable() { return twistAvailable; }
    public void setTwistAvailable(boolean twistAvailable) { this.twistAvailable = twistAvailable; }
    public boolean isContactSizeAvailable() { return contactSizeAvailable; }
    public void setContactSizeAvailable(boolean contactSizeAvailable) { this.contactSizeAvailable = contactSizeAvailable; }
    public Map<String, String> getDevice() { return device; }
    public void setDevice(Map<String, String> device) { this.device = device != null ? device : new LinkedHashMap<>(); }
    public List<List<double[]>> getStrokes() { return strokes; }
    public void setStrokes(List<List<double[]>> strokes) { this.strokes = strokes != null ? strokes : new ArrayList<>(); }

    public static int countPoints(List<List<double[]>> strokes) {
        int n = 0;
        for (List<double[]> s : strokes) if (s != null) n += s.size();
        return n;
    }

    /** True when every point has the nine numbers and finite values; strokes must not be empty. */
    public boolean isWellFormed() {
        if (strokes == null || strokes.isEmpty()) return false;
        for (List<double[]> s : strokes) {
            if (s == null || s.isEmpty()) return false;
            for (double[] p : s) {
                if (p == null || p.length != POINT_SIZE) return false;
                for (double v : p) if (Double.isNaN(v) || Double.isInfinite(v)) return false;
            }
        }
        return true;
    }

    /**
     * Fills the summary fields from the strokes. "Available" means the values are not all the same (touch screens often report a
     * constant pressure of 0 or 0.5) and the source can have them: pressure and tilt for a pen or a pad, contact size for touch.
     */
    public void recompute() {
        strokeCount = strokes.size();
        pointCount = countPoints(strokes);
        double tMax = 0, sum = 0, max = 0, down = 0;
        double[] first = null;
        boolean pVar = false, tiltVar = false, twistVar = false, cVar = false;
        for (List<double[]> s : strokes) {
            double t0 = Double.MAX_VALUE, t1 = 0;
            for (double[] p : s) {
                tMax = Math.max(tMax, p[2]);
                t0 = Math.min(t0, p[2]);
                t1 = Math.max(t1, p[2]);
                sum += p[3];
                max = Math.max(max, p[3]);
                if (first == null) first = p;
                else {
                    if (Math.abs(p[3] - first[3]) > 1e-6) pVar = true;
                    if (p[4] != first[4] || p[5] != first[5]) tiltVar = true;
                    if (p[6] != first[6]) twistVar = true;
                    if (p[7] != first[7] || p[8] != first[8]) cVar = true;
                }
            }
            down += Math.max(0, t1 - t0);
        }
        durationMs = Math.round(tMax);
        samplesPerSecond = down > 0 ? Math.round(pointCount / (down / 1000.0) * 10.0) / 10.0 : 0;
        boolean stylus = "pen".equals(pointerType) || PAD.equals(source);
        pressureAvailable = stylus && pVar;
        pressureMean = pressureAvailable && pointCount > 0 ? round3(sum / pointCount) : null;
        pressureMax = pressureAvailable ? round3(max) : null;
        tiltAvailable = stylus && tiltVar;
        twistAvailable = stylus && twistVar;
        contactSizeAvailable = cVar;
    }

    /** SHA-256 over the strokes, written the same way every time, so the PDF can point to exactly this data. */
    public String strokesSha256() {
        StringBuilder sb = new StringBuilder();
        for (List<double[]> s : strokes) {
            sb.append('[');
            for (double[] p : s) {
                for (int i = 0; i < p.length; i++) sb.append(i == 0 ? "" : ",").append(num(p[i]));
                sb.append(';');
            }
            sb.append(']');
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : h) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One line for the PDF and the detail page, in German. */
    public String summaryText() {
        String how = PAD.equals(source) ? "Unterschriftenpad" : "pen".equals(pointerType) ? "Stift" : "mouse".equals(pointerType) ? "Maus" : "Finger";
        String model = PAD.equals(source) ? " (" + (device.getOrDefault("padVendor", "") + " " + device.getOrDefault("padModel", "")).trim() + ")" : "";
        return String.format(Locale.GERMANY, "Dynamische Unterschriftsdaten erfasst: %s%s, %d Strich%s, %d Punkte, %.1f s, Druck %s, Neigung %s",
                how, model.equals(" ()") ? "" : model, strokeCount, strokeCount == 1 ? "" : "e", pointCount, durationMs / 1000.0,
                pressureAvailable ? "erfasst" : "nicht verfügbar", tiltAvailable ? "erfasst" : "nicht verfügbar");
    }

    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    private static String num(double v) { return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v); }
}
