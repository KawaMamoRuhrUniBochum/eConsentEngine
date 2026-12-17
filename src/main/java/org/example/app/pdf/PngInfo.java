package org.example.app.pdf;

/** Width and height of a PNG from its header, so a signature can be scaled without decoding it. */
public final class PngInfo {
    private PngInfo() { }

    public record Size(int width, int height) { }

    /** Null when the bytes are not a PNG with a readable header. */
    public static Size sizeOf(byte[] png) {
        if (png == null || png.length < 24) return null;
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < 8; i++) if (png[i] != sig[i]) return null;
        int w = readInt(png, 16), h = readInt(png, 20);
        return w > 0 && h > 0 && w < 100_000 && h < 100_000 ? new Size(w, h) : null;
    }

    private static int readInt(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16) | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }
}
