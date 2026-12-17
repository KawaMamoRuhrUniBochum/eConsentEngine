package org.example.app.pdf;

/** One piece of text in the document: a heading, a paragraph, a bullet or a table row. */
public record PdfBlock(Kind kind, String text) {
    public enum Kind { H1, H2, H3, PARAGRAPH, BULLET, ROW }
}
