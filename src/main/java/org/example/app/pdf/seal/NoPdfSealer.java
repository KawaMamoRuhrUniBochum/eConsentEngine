package org.example.app.pdf.seal;

/** Used when no certificate is configured: the PDF stays unsealed and says so in the record. */
public class NoPdfSealer implements PdfSealer {
    @Override
    public Result seal(byte[] pdf, String reason) {
        return new Result(pdf, false, "not sealed (no certificate configured)");
    }
}
