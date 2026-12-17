package org.example.app.pdf;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PdfLayout: wrapping, page breaks, signatures, footer (fake font metrics)")
class PdfLayoutTest {

    /** Every character is 0.5 em wide, bold 0.6 em. */
    private static final TextMeasurer METRICS = (text, bold, size) -> text.length() * size * (bold ? 0.6 : 0.5);

    private static byte[] png(int w, int h) {
        byte[] b = new byte[33];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, b, 0, 8);
        b[11] = 13; b[12] = 'I'; b[13] = 'H'; b[14] = 'D'; b[15] = 'R';
        b[16] = (byte) (w >> 24); b[17] = (byte) (w >> 16); b[18] = (byte) (w >> 8); b[19] = (byte) w;
        b[20] = (byte) (h >> 24); b[21] = (byte) (h >> 16); b[22] = (byte) (h >> 8); b[23] = (byte) h;
        return b;
    }

    private static PdfDocumentModel model(List<PdfBlock> text, List<PdfDocumentModel.AnswerLine> answers,
                                          List<PdfDocumentModel.SignatureSection> sigs) {
        return new PdfDocumentModel("Einwilligungserklärung", List.of("Patient: Max"), text, answers, sigs,
                "Einwilligung 123 · Hash abc", Instant.parse("2026-12-17T08:00:00Z"));
    }

    private static List<PdfLayout.Text> texts(List<PdfLayout.Page> pages) {
        List<PdfLayout.Text> out = new ArrayList<>();
        for (PdfLayout.Page p : pages) for (PdfLayout.Item i : p.items()) if (i instanceof PdfLayout.Text t) out.add(t);
        return out;
    }

    @Test
    @DisplayName("wrap breaks at word boundaries and respects the width")
    void wrap() {
        List<String> lines = PdfLayout.wrap("aaa bbb ccc ddd", false, 10, 40, METRICS); // 8 chars per line
        assertEquals(List.of("aaa bbb", "ccc ddd"), lines);
        for (String l : lines) assertTrue(METRICS.width(l, false, 10) <= 40);
    }

    @Test
    @DisplayName("a word wider than the line is broken, nothing is lost")
    void longWord() {
        String w = "x".repeat(50);
        List<String> lines = PdfLayout.wrap(w, false, 10, 40, METRICS);
        assertTrue(lines.size() > 1);
        assertEquals(w, String.join("", lines));
        for (String l : lines) assertTrue(METRICS.width(l, false, 10) <= 40);
    }

    @Test
    @DisplayName("empty text gives no lines")
    void emptyWrap() {
        assertTrue(PdfLayout.wrap("", false, 10, 100, METRICS).isEmpty());
        assertTrue(PdfLayout.wrap(null, false, 10, 100, METRICS).isEmpty());
    }

    @Test
    @DisplayName("a long text flows to further pages and every text line stays inside the margins")
    void pageBreaks() {
        List<PdfBlock> text = new ArrayList<>();
        for (int i = 0; i < 120; i++) text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Absatz " + i + " " + "wort ".repeat(60)));
        List<PdfLayout.Page> pages = PdfLayout.layout(model(text, List.of(), List.of()), METRICS);
        assertTrue(pages.size() > 3, "pages: " + pages.size());
        for (PdfLayout.Text t : texts(pages)) {
            assertTrue(t.x() >= PdfLayout.MARGIN - 0.01, "x " + t.x());
            assertTrue(t.y() <= PdfLayout.PAGE_H - PdfLayout.MARGIN + 0.01, "y " + t.y());
            assertTrue(t.y() >= 0, "y " + t.y());
            if (t.size() > 9) assertTrue(t.y() >= PdfLayout.MARGIN + PdfLayout.FOOTER_H - 0.5, "body text in the footer area: " + t);
            assertTrue(t.x() + METRICS.width(t.text(), t.bold(), t.size()) <= PdfLayout.PAGE_W - PdfLayout.MARGIN + 0.5, "too wide: " + t.text());
        }
    }

    @Test
    @DisplayName("no text is lost: every word of the input is on some page")
    void nothingLost() {
        List<PdfBlock> text = new ArrayList<>();
        for (int i = 0; i < 40; i++) text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "eins" + i + " zwei" + i + " drei" + i));
        String all = String.join(" ", texts(PdfLayout.layout(model(text, List.of(), List.of()), METRICS)).stream().map(PdfLayout.Text::text).toList());
        for (int i = 0; i < 40; i++) { assertTrue(all.contains("eins" + i)); assertTrue(all.contains("drei" + i)); }
    }

    @Test
    @DisplayName("every page has a footer with 'Seite i von n' and the document footer")
    void footer() {
        List<PdfBlock> text = new ArrayList<>();
        for (int i = 0; i < 80; i++) text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Absatz " + i + " " + "wort ".repeat(40)));
        List<PdfLayout.Page> pages = PdfLayout.layout(model(text, List.of(), List.of()), METRICS);
        int n = pages.size();
        for (int i = 0; i < n; i++) {
            List<String> t = pages.get(i).items().stream().filter(x -> x instanceof PdfLayout.Text).map(x -> ((PdfLayout.Text) x).text()).toList();
            assertTrue(t.contains("Seite " + (i + 1) + " von " + n), "page " + i);
            assertTrue(t.stream().anyMatch(s -> s.contains("Hash abc")), "footer text on page " + i);
        }
    }

    @Test
    @DisplayName("answers: label left, Ja/Nein right on the same line; long labels wrap")
    void answers() {
        List<PdfDocumentModel.AnswerLine> a = List.of(new PdfDocumentModel.AnswerLine("Kurz", "Ja"),
                new PdfDocumentModel.AnswerLine("Sehr ".repeat(40) + "lang", "Nein"));
        List<PdfLayout.Text> t = texts(PdfLayout.layout(model(List.of(), a, List.of()), METRICS));
        PdfLayout.Text ja = t.stream().filter(x -> x.text().equals("Ja")).findFirst().orElseThrow();
        PdfLayout.Text kurz = t.stream().filter(x -> x.text().equals("Kurz")).findFirst().orElseThrow();
        assertEquals(kurz.y(), ja.y(), 0.001);
        assertTrue(ja.x() > kurz.x());
        PdfLayout.Text nein = t.stream().filter(x -> x.text().equals("Nein")).findFirst().orElseThrow();
        long labelLines = t.stream().filter(x -> x.text().startsWith("Sehr") || x.text().endsWith("lang")).count();
        assertTrue(labelLines >= 2);
        assertTrue(nein.bold());
    }

    @Test
    @DisplayName("two signatures stand side by side, images are scaled to fit and keep their ratio")
    void signatures() {
        var s1 = new PdfDocumentModel.SignatureSection("Patientin / Patient", "Max Mustermann", null, "17.12.2026 08:00", png(800, 250), null);
        var s2 = new PdfDocumentModel.SignatureSection("Aufklärende Person", "Dr. Anna Beispiel", "Ärztin", "17.12.2026 08:05", png(800, 250), null);
        List<PdfLayout.Page> pages = PdfLayout.layout(model(List.of(), List.of(), List.of(s1, s2)), METRICS);
        List<PdfLayout.Image> imgs = new ArrayList<>();
        for (PdfLayout.Page p : pages) for (PdfLayout.Item i : p.items()) if (i instanceof PdfLayout.Image im) imgs.add(im);
        assertEquals(2, imgs.size());
        assertTrue(imgs.get(1).x() > imgs.get(0).x() + imgs.get(0).w(), "second column to the right");
        for (PdfLayout.Image im : imgs) {
            assertEquals(800.0 / 250.0, im.w() / im.h(), 0.01);
            assertTrue(im.h() <= 80.01);
            assertTrue(im.x() + im.w() <= PdfLayout.PAGE_W - PdfLayout.MARGIN + 0.01);
        }
        String all = texts(pages).stream().map(PdfLayout.Text::text).reduce("", (a, b) -> a + "|" + b);
        assertTrue(all.contains("Dr. Anna Beispiel, Ärztin"));
        assertTrue(all.contains("Max Mustermann"));
    }

    @Test
    @DisplayName("the signatures are not split from their heading across pages")
    void signaturesStayTogether() {
        List<PdfBlock> text = new ArrayList<>();
        for (int i = 0; i < 61; i++) text.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Zeile " + i));
        for (int fill = 0; fill < 30; fill++) {
            List<PdfBlock> t = new ArrayList<>(text);
            for (int k = 0; k < fill; k++) t.add(new PdfBlock(PdfBlock.Kind.PARAGRAPH, "Fuell " + k));
            var s = new PdfDocumentModel.SignatureSection("Patientin / Patient", "Max", null, "x", png(800, 250), null);
            List<PdfLayout.Page> pages = PdfLayout.layout(model(t, List.of(), List.of(s)), METRICS);
            for (PdfLayout.Page p : pages) {
                boolean role = p.items().stream().anyMatch(i -> i instanceof PdfLayout.Text x && x.text().equals("Patientin / Patient"));
                boolean img = p.items().stream().anyMatch(i -> i instanceof PdfLayout.Image);
                assertEquals(role, img, "heading and image on different pages with fill " + fill);
                if (img) for (PdfLayout.Item i : p.items()) if (i instanceof PdfLayout.Image im) assertTrue(im.y() >= PdfLayout.MARGIN + PdfLayout.FOOTER_H - 0.5, "image over the footer, fill " + fill);
            }
        }
    }

    @Test
    @DisplayName("a signature that cannot be shown as an image gets a note instead")
    void noImage() {
        var s = new PdfDocumentModel.SignatureSection("Patientin / Patient", "Max", null, "x", new byte[]{1, 2, 3}, "Format nicht darstellbar");
        List<PdfLayout.Page> pages = PdfLayout.layout(model(List.of(), List.of(), List.of(s)), METRICS);
        assertTrue(texts(pages).stream().anyMatch(t -> t.text().equals("Format nicht darstellbar")));
        assertTrue(pages.stream().flatMap(p -> p.items().stream()).noneMatch(i -> i instanceof PdfLayout.Image));
    }

    @Test
    @DisplayName("PNG header: size is read, anything else gives null")
    void pngInfo() {
        assertEquals(new PngInfo.Size(800, 250), PngInfo.sizeOf(png(800, 250)));
        assertNull(PngInfo.sizeOf(new byte[]{1, 2, 3}));
        assertNull(PngInfo.sizeOf(null));
        byte[] bad = png(800, 250); bad[1] = 'X';
        assertNull(PngInfo.sizeOf(bad));
        assertNull(PngInfo.sizeOf(png(0, 10)));
    }
}
