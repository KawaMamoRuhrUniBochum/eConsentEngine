package org.example.app.pdf.seal;

/** Puts the institution's electronic seal on a finished PDF. */
public interface PdfSealer {

    /** @param pdf a finished PDF; @param reason shown in the seal (e.g. "Einwilligung 1234") */
    Result seal(byte[] pdf, String reason);

    /** `sealed` is false when no seal was applied (no certificate configured). `description` says what was done. */
    record Result(byte[] pdf, boolean sealed, String description) { }
}
