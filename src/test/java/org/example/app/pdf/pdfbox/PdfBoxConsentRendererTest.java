package org.example.app.pdf.pdfbox;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.example.app.pdf.PdfBlock;
import org.example.app.pdf.PdfDocumentModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Needs PDFBox (a real PDF is written and read back). */
@DisplayName("PdfBoxConsentRenderer: a real PDF with embedded fonts, PDF/A markers and both signatures")
public class PdfBoxConsentRendererTest {

    static byte[] signaturePng() throws Exception {
        BufferedImage img = new BufferedImage(800, 250, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, 800, 250);
        g.setColor(Color.BLACK); g.drawLine(50, 200, 700, 60);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    public static PdfDocumentModel model(int paragraphs) throws Exception {
        List<PdfBlock> text = new ArrayList<>();
        text.add(new PdfBlock(PdfBlock.Kind.H3, "1. Erhebung und Nutzung"));
        for (int i = 0; i < paragraphs; i++) text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Absatz " + i + ": Größe, Ärzte, Übung, ß – „Zitat“. " + "Text ".repeat(50)));
        text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Sonderzeichen ☃ und 𝄞 dürfen nicht abstürzen."));
        byte[] png = signaturePng();
        return new PdfDocumentModel("Einwilligungserklärung", List.of("Patient/in: Max Mustermann · Patient/1"), text,
                List.of(new PdfDocumentModel.AnswerLine("Pflichtfrage (erforderlich)", "Ja"), new PdfDocumentModel.AnswerLine("Freiwillige Frage", "Nein")),
                List.of(new PdfDocumentModel.SignatureSection("Patientin / Patient", "Max Mustermann", null, "17.12.2026 08:00", png, null),
                        new PdfDocumentModel.SignatureSection("Aufklärende Person", "Dr. Anna Beispiel", "Ärztin", "17.12.2026 08:05", png, null)),
                "Einwilligung 123 · Hash abc", Instant.parse("2026-12-17T08:00:00Z"));
    }

    @Test
    @DisplayName("renders a PDF that can be read back: text, umlauts, names, several pages")
    void renders() throws Exception {
        byte[] pdf = new PdfBoxConsentRenderer().render(model(60));
        assertEquals("%PDF-", new String(pdf, 0, 5, StandardCharsets.US_ASCII));
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertTrue(doc.getNumberOfPages() > 1);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("Einwilligungserklärung"));
            assertTrue(text.contains("Max Mustermann"));
            assertTrue(text.contains("Dr. Anna Beispiel"));
            assertTrue(text.contains("Größe, Ärzte, Übung"));
            assertTrue(text.contains("Seite 1 von " + doc.getNumberOfPages()));
        }
    }

    @Test
    @DisplayName("PDF/A markers: XMP with part 2 / B, an sRGB output intent, embedded fonts, no unembedded fonts")
    void pdfaMarkers() throws Exception {
        byte[] pdf = new PdfBoxConsentRenderer().render(model(3));
        try (PDDocument doc = PDDocument.load(pdf)) {
            var md = doc.getDocumentCatalog().getMetadata();
            assertNotNull(md);
            String xmp = new String(md.toByteArray(), StandardCharsets.UTF_8);
            assertTrue(xmp.contains("<pdfaid:part>2</pdfaid:part>") && xmp.contains("<pdfaid:conformance>B</pdfaid:conformance>"));
            assertEquals(1, doc.getDocumentCatalog().getOutputIntents().size());
            for (var page : doc.getPages()) {
                for (var name : page.getResources().getFontNames()) assertTrue(page.getResources().getFont(name).isEmbedded(), "font not embedded: " + name);
            }
            assertEquals("Einwilligungserklärung", doc.getDocumentInformation().getTitle());
        }
    }

    @Test
    @DisplayName("both signature images are in the PDF")
    void images() throws Exception {
        byte[] pdf = new PdfBoxConsentRenderer().render(model(1));
        try (PDDocument doc = PDDocument.load(pdf)) {
            int images = 0;
            for (var page : doc.getPages()) {
                for (var name : page.getResources().getXObjectNames()) if (page.getResources().isImageXObject(name)) images++;
            }
            assertEquals(2, images);
        }
    }

    @Test
    @DisplayName("an empty text still gives a valid PDF")
    void minimal() throws Exception {
        PdfDocumentModel m = new PdfDocumentModel("Titel", List.of(), List.of(), List.of(), List.of(), "Fuß", Instant.parse("2026-12-17T08:00:00Z"));
        try (PDDocument doc = PDDocument.load(new PdfBoxConsentRenderer().render(m))) {
            assertEquals(1, doc.getNumberOfPages());
        }
    }

    @Test
    @DisplayName("extra metadata entries (dynamic signature data) are written into the information dictionary; bad keys are skipped")
    void extraMetadata() throws Exception {
        java.util.Map<String, String> meta = new java.util.LinkedHashMap<>();
        meta.put("ECONSENT_SignatureDynamics_1", "Dynamische Unterschriftsdaten erfasst: Stift; SHA-256 der gespeicherten Strichdaten: abc");
        meta.put("bad key with spaces", "x");
        PdfDocumentModel m = new PdfDocumentModel("Titel", List.of("Zeile"), List.of(), List.of(), List.of(), "Fuß", Instant.parse("2026-12-26T08:00:00Z"), meta);
        try (PDDocument doc = PDDocument.load(new PdfBoxConsentRenderer().render(m))) {
            var info = doc.getDocumentInformation();
            assertTrue(info.getCustomMetadataValue("ECONSENT_SignatureDynamics_1").contains("SHA-256"));
            assertNull(info.getCustomMetadataValue("bad key with spaces"));
        }
    }
}
