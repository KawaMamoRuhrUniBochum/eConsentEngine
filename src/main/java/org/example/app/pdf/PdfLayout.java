package org.example.app.pdf;

import java.util.ArrayList;
import java.util.List;

/**
 * Places the document on A4 pages: wraps text, breaks pages, keeps the signatures together, adds the footer.
 * Pure arithmetic on a {@link TextMeasurer}, so it is tested without a PDF library.
 * Coordinates are PDF coordinates (origin bottom left); text items give the baseline.
 */
public final class PdfLayout {
    private PdfLayout() { }

    public static final double PAGE_W = 595.28, PAGE_H = 841.89, MARGIN = 56, FOOTER_H = 40;
    static final double BODY = 10.5, SMALL = 8.5, LEADING = 1.35;

    public sealed interface Item permits Text, Image, Line { }
    public record Text(double x, double y, String text, boolean bold, double size) implements Item { }
    public record Image(double x, double y, double w, double h, byte[] png) implements Item { }
    public record Line(double x1, double y1, double x2, double y2) implements Item { }
    public record Page(List<Item> items) { }

    public static List<Page> layout(PdfDocumentModel m, TextMeasurer meas) {
        Cursor c = new Cursor(meas);
        c.text(m.title(), true, 20, 6);
        for (String h : m.headerLines()) c.text(h, false, BODY, 0);
        c.gap(10);
        c.rule();
        c.gap(8);

        if (!m.text().isEmpty()) {
            c.text("Text der Einwilligung", true, 13, 4);
            for (PdfBlock b : m.text()) {
                switch (b.kind()) {
                    case H1 -> c.text(b.text(), true, 14, 3);
                    case H2 -> c.text(b.text(), true, 12, 3);
                    case H3 -> c.text(b.text(), true, 11, 2);
                    case BULLET -> c.indented("\u2022 " + b.text(), 14, false, BODY, 2);
                    case ROW -> c.indented(b.text(), 8, false, SMALL + 1, 2);
                    default -> c.text(b.text(), false, BODY, 4);
                }
            }
            c.gap(8);
        }

        if (!m.answers().isEmpty()) {
            c.ensure(60);
            c.text("Antworten der Patientin / des Patienten", true, 13, 4);
            for (PdfDocumentModel.AnswerLine a : m.answers()) c.answer(a.label(), a.answer());
            c.gap(10);
        }

        if (!m.signatures().isEmpty()) {
            c.signatures(m.signatures());
        }

        List<Page> pages = c.finish();
        footer(pages, m.footer(), meas);
        return pages;
    }

    private static void footer(List<Page> pages, String footer, TextMeasurer meas) {
        int n = pages.size();
        for (int i = 0; i < n; i++) {
            List<Item> items = pages.get(i).items();
            items.add(new Line(MARGIN, MARGIN, PAGE_W - MARGIN, MARGIN));
            String label = "Seite " + (i + 1) + " von " + n;
            double w = meas.width(label, false, SMALL);
            items.add(new Text(PAGE_W - MARGIN - w, MARGIN - 12, label, false, SMALL));
            double max = PAGE_W - 2 * MARGIN - w - 12;
            double y = MARGIN - 12;
            for (String line : wrap(footer, false, SMALL, max, meas)) {
                items.add(new Text(MARGIN, y, line, false, SMALL));
                y -= SMALL * LEADING;
            }
        }
    }

    /** Greedy word wrap. A word wider than the line is broken. Never returns null; an empty text gives no lines. */
    public static List<String> wrap(String text, boolean bold, double size, double maxWidth, TextMeasurer meas) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) return lines;
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split(" +")) {
            String candidate = line.length() == 0 ? word : line + " " + word;
            if (meas.width(candidate, bold, size) <= maxWidth) { line.setLength(0); line.append(candidate); continue; }
            if (line.length() > 0) { lines.add(line.toString()); line.setLength(0); }
            while (meas.width(word, bold, size) > maxWidth && word.length() > 1) {
                int cut = word.length() - 1;
                while (cut > 1 && meas.width(word.substring(0, cut), bold, size) > maxWidth) cut--;
                lines.add(word.substring(0, cut));
                word = word.substring(cut);
            }
            line.append(word);
        }
        if (line.length() > 0) lines.add(line.toString());
        return lines;
    }

    /** Running position on the current page. */
    private static final class Cursor {
        private final TextMeasurer meas;
        private final List<Page> pages = new ArrayList<>();
        private List<Item> items;
        private double y;
        private final double top = PAGE_H - MARGIN, bottom = MARGIN + FOOTER_H, width = PAGE_W - 2 * MARGIN;

        Cursor(TextMeasurer meas) { this.meas = meas; newPage(); }

        private void newPage() { items = new ArrayList<>(); pages.add(new Page(items)); y = top; }

        void ensure(double height) { if (y - height < bottom) newPage(); }

        void gap(double h) { y -= h; }

        void rule() { items.add(new Line(MARGIN, y, PAGE_W - MARGIN, y)); }

        void text(String t, boolean bold, double size, double after) { block(t, bold, size, after, 0, width); }

        void indented(String t, double indent, boolean bold, double size, double after) { block(t, bold, size, after, indent, width - indent); }

        private void block(String t, boolean bold, double size, double after, double indent, double maxW) {
            double lead = size * LEADING;
            for (String line : wrap(t, bold, size, maxW, meas)) {
                if (y - lead < bottom) newPage();
                y -= lead;
                items.add(new Text(MARGIN + indent, y, line, bold, size));
            }
            y -= after;
        }

        void answer(String label, String answer) {
            double ansW = 60, gapW = 12, labelW = width - ansW - gapW;
            List<String> lines = wrap(label, false, BODY, labelW, meas);
            double lead = BODY * LEADING;
            if (y - lead * Math.max(1, Math.min(lines.size(), 3)) < bottom) newPage();
            boolean first = true;
            for (String line : lines) {
                if (y - lead < bottom) newPage();
                y -= lead;
                items.add(new Text(MARGIN, y, line, false, BODY));
                if (first) { items.add(new Text(MARGIN + labelW + gapW, y, answer, true, BODY)); first = false; }
            }
            y -= 3;
        }

        void signatures(List<PdfDocumentModel.SignatureSection> sigs) {
            double colGap = 24;
            int cols = Math.min(2, sigs.size());
            double colW = (width - colGap * (cols - 1)) / cols;
            double imgH = 80;
            double need = 28 + imgH + 6 + 3 * SMALL * LEADING + 14;
            for (int i = 0; i < sigs.size(); i += cols) {
                ensure(need);
                double rowTop = y;
                double rowBottom = y;
                for (int k = 0; k < cols && i + k < sigs.size(); k++) {
                    PdfDocumentModel.SignatureSection s = sigs.get(i + k);
                    double x = MARGIN + k * (colW + colGap);
                    double cy = rowTop;
                    cy -= 12;
                    items.add(new Text(x, cy, s.role(), true, 11));
                    cy -= 6;
                    items.add(new Line(x, cy, x + colW, cy));
                    PngInfo.Size size = PngInfo.sizeOf(s.png());
                    if (size != null) {
                        double scale = Math.min(colW / size.width(), imgH / size.height());
                        double w = size.width() * scale, h = size.height() * scale;
                        items.add(new Image(x, cy - 4 - h, w, h, s.png()));
                        cy -= 4 + h;
                    } else {
                        cy -= 14;
                        items.add(new Text(x, cy, s.note() != null ? s.note() : "Keine Unterschrift darstellbar", false, SMALL));
                        cy -= imgH - 14;
                    }
                    cy -= 6;
                    String who = s.name() + (s.function() != null && !s.function().isBlank() ? ", " + s.function() : "");
                    for (String line : wrap(who, true, SMALL + 1, colW, meas)) { cy -= (SMALL + 1) * LEADING; items.add(new Text(x, cy, line, true, SMALL + 1)); }
                    for (String line : wrap(s.signedAt(), false, SMALL, colW, meas)) { cy -= SMALL * LEADING; items.add(new Text(x, cy, line, false, SMALL)); }
                    rowBottom = Math.min(rowBottom == rowTop ? cy : rowBottom, cy);
                }
                y = rowBottom - 14;
            }
        }

        List<Page> finish() { return pages; }
    }
}
