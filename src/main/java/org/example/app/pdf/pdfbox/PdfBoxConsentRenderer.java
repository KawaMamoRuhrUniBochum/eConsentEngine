package org.example.app.pdf.pdfbox;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.example.app.pdf.ConsentPdfRenderer;
import org.example.app.pdf.PdfDocumentModel;
import org.example.app.pdf.PdfLayout;
import org.example.app.pdf.TextMeasurer;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Draws the laid-out document with Apache PDFBox as PDF/A-2b: fonts embedded (DejaVu Sans), sRGB output intent,
 * XMP metadata. The page arithmetic is in {@link PdfLayout}; this class only draws what it is told.
 * Run veraPDF over a sample once to confirm the conformance (see the README).
 */
public class PdfBoxConsentRenderer implements ConsentPdfRenderer {

    private static final String FONT_REGULAR = "/fonts/DejaVuSans.ttf";
    private static final String FONT_BOLD = "/fonts/DejaVuSans-Bold.ttf";

    @Override
    public byte[] render(PdfDocumentModel model) {
        try (PDDocument doc = new PDDocument()) {
            PDFont regular = loadFont(doc, FONT_REGULAR);
            PDFont bold = loadFont(doc, FONT_BOLD);
            Fonts fonts = new Fonts(regular, bold);

            PdfDocumentModel safe = sanitise(model, fonts);
            List<PdfLayout.Page> pages = PdfLayout.layout(safe, fonts);
            int n = 0;
            for (PdfLayout.Page page : pages) {
                PDPage p = new PDPage(new PDRectangle((float) PdfLayout.PAGE_W, (float) PdfLayout.PAGE_H));
                doc.addPage(p);
                try (PDPageContentStream cs = new PDPageContentStream(doc, p)) {
                    for (PdfLayout.Item item : page.items()) draw(doc, cs, item, regular, bold, n++);
                }
            }
            addPdfAParts(doc, safe);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void draw(PDDocument doc, PDPageContentStream cs, PdfLayout.Item item, PDFont regular, PDFont bold, int index) throws IOException {
        if (item instanceof PdfLayout.Text t) {
            cs.beginText();
            cs.setFont(t.bold() ? bold : regular, (float) t.size());
            cs.newLineAtOffset((float) t.x(), (float) t.y());
            cs.showText(t.text());
            cs.endText();
        } else if (item instanceof PdfLayout.Line l) {
            cs.setLineWidth(0.6f);
            cs.moveTo((float) l.x1(), (float) l.y1());
            cs.lineTo((float) l.x2(), (float) l.y2());
            cs.stroke();
        } else if (item instanceof PdfLayout.Image im) {
            PDImageXObject img = PDImageXObject.createFromByteArray(doc, im.png(), "signature-" + index);
            cs.drawImage(img, (float) im.x(), (float) im.y(), (float) im.w(), (float) im.h());
        }
    }

    private static PDFont loadFont(PDDocument doc, String resource) throws IOException {
        try (InputStream in = PdfBoxConsentRenderer.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Font not found on the class path: " + resource);
            return PDType0Font.load(doc, in);
        }
    }

    /** Measures with the real fonts. */
    private record Fonts(PDFont regular, PDFont bold) implements TextMeasurer {
        @Override
        public double width(String text, boolean isBold, double size) {
            try {
                return (isBold ? bold : regular).getStringWidth(text) / 1000.0 * size;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /** Replaces characters the font cannot show (and control characters) so drawing never fails. */
        String clean(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder();
            s.codePoints().forEach(cp -> {
                String ch = new String(Character.toChars(cp));
                if (Character.isISOControl(cp)) { sb.append(' '); return; }
                try {
                    regular.encode(ch);
                    bold.encode(ch);
                    sb.append(ch);
                } catch (IllegalArgumentException | IOException e) {
                    sb.append('?');
                }
            });
            return sb.toString();
        }
    }

    private static PdfDocumentModel sanitise(PdfDocumentModel m, Fonts f) {
        return new PdfDocumentModel(f.clean(m.title()),
                m.headerLines().stream().map(f::clean).toList(),
                m.text().stream().map(b -> new org.example.app.pdf.PdfBlock(b.kind(), f.clean(b.text()))).toList(),
                m.answers().stream().map(a -> new PdfDocumentModel.AnswerLine(f.clean(a.label()), f.clean(a.answer()))).toList(),
                m.signatures().stream().map(s -> new PdfDocumentModel.SignatureSection(f.clean(s.role()), f.clean(s.name()),
                        f.clean(s.function()), f.clean(s.signedAt()), s.png(), f.clean(s.note()))).toList(),
                f.clean(m.footer()), m.createdAt(), m.metadata() == null ? java.util.Map.of() : m.metadata());
    }

    private static void addPdfAParts(PDDocument doc, PdfDocumentModel m) throws IOException {
        Instant created = m.createdAt();
        Calendar cal = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(created.toEpochMilli());

        PDDocumentInformation info = doc.getDocumentInformation();
        info.setTitle(m.title());
        info.setProducer("eConsent engine");
        info.setCreator("eConsent engine");
        info.setCreationDate(cal);
        info.setModificationDate(cal);
        if (m.metadata() != null) m.metadata().forEach((k, v) -> { if (k != null && k.matches("[A-Za-z0-9_]{1,60}") && v != null) info.setCustomMetadataValue(k, v); });

        doc.getDocumentCatalog().setLanguage("de-DE");
        doc.getDocument().setVersion(1.7f);

        byte[] icc = ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData();
        PDOutputIntent intent = new PDOutputIntent(doc, new ByteArrayInputStream(icc));
        intent.setInfo("sRGB IEC61966-2.1");
        intent.setOutputCondition("sRGB IEC61966-2.1");
        intent.setOutputConditionIdentifier("sRGB IEC61966-2.1");
        intent.setRegistryName("http://www.color.org");
        doc.getDocumentCatalog().addOutputIntent(intent);

        PDMetadata metadata = new PDMetadata(doc);
        metadata.importXMPMetadata(xmp(m.title(), created).getBytes(StandardCharsets.UTF_8));
        doc.getDocumentCatalog().setMetadata(metadata);
    }

    static String xmp(String title, Instant created) {
        String date = DateTimeFormatter.ISO_INSTANT.format(created.atOffset(ZoneOffset.UTC).toInstant());
        return "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "  <rdf:Description rdf:about=\"\" xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\">\n"
                + "   <pdfaid:part>2</pdfaid:part>\n   <pdfaid:conformance>B</pdfaid:conformance>\n  </rdf:Description>\n"
                + "  <rdf:Description rdf:about=\"\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n"
                + "   <dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">" + escape(title) + "</rdf:li></rdf:Alt></dc:title>\n  </rdf:Description>\n"
                + "  <rdf:Description rdf:about=\"\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\">\n"
                + "   <xmp:CreatorTool>eConsent engine</xmp:CreatorTool>\n"
                + "   <xmp:CreateDate>" + date + "</xmp:CreateDate>\n   <xmp:ModifyDate>" + date + "</xmp:ModifyDate>\n  </rdf:Description>\n"
                + "  <rdf:Description rdf:about=\"\" xmlns:pdf=\"http://ns.adobe.com/pdf/1.3/\">\n"
                + "   <pdf:Producer>eConsent engine</pdf:Producer>\n  </rdf:Description>\n"
                + " </rdf:RDF>\n</x:xmpmeta>\n<?xpacket end=\"w\"?>";
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
