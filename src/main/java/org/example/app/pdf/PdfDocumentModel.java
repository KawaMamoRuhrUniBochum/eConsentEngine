package org.example.app.pdf;

import java.util.List;

/** Everything that goes into the PDF, as plain data. `metadata` are extra entries of the PDF information dictionary (keys: letters, digits, underscore). The layout and the PDF library work from this. */
public record PdfDocumentModel(String title, List<String> headerLines, List<PdfBlock> text,
                               List<AnswerLine> answers, List<SignatureSection> signatures, String footer,
                               java.time.Instant createdAt, java.util.Map<String, String> metadata) {

    public PdfDocumentModel(String title, List<String> headerLines, List<PdfBlock> text, List<AnswerLine> answers,
                            List<SignatureSection> signatures, String footer, java.time.Instant createdAt) {
        this(title, headerLines, text, answers, signatures, footer, createdAt, java.util.Map.of());
    }

    /** One question with the patient's answer ("Ja" / "Nein"). */
    public record AnswerLine(String label, String answer) { }

    /** A signature with who signed, in which function and when. `png` may be null if it cannot be shown. */
    public record SignatureSection(String role, String name, String function, String signedAt, byte[] png,
                                   String note) { }
}
