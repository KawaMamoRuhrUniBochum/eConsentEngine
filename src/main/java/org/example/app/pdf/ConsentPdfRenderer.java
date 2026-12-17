package org.example.app.pdf;

/** Turns the document model into PDF bytes (PDF/A). */
public interface ConsentPdfRenderer {
    byte[] render(PdfDocumentModel model);
}
