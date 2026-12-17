package org.example.app.pdf;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Turns the consent text (HTML written in gICS) into plain text blocks. Formatting inside a block (bold, colours)
 * is dropped; headings, paragraphs, list items and table rows stay separate blocks. Scripts, styles and images
 * are ignored, so nothing from the template can reach the PDF but text.
 */
public final class HtmlToBlocks {
    private HtmlToBlocks() { }

    private static final Set<String> SKIP = Set.of("script", "style", "head", "img", "svg", "iframe", "object", "embed");
    private static final Set<String> BLOCK = Set.of("address", "article", "aside", "blockquote", "body", "div", "dl",
            "dt", "dd", "fieldset", "figure", "footer", "form", "header", "hr", "main", "nav", "ol", "pre", "section",
            "table", "tbody", "thead", "tfoot", "ul", "html");

    public static List<PdfBlock> convert(String html) {
        List<PdfBlock> out = new ArrayList<>();
        if (html == null || html.isBlank()) return out;
        Element body = Jsoup.parse(html).body();
        walk(body, out);
        return out;
    }

    private static void walk(Element parent, List<PdfBlock> out) {
        StringBuilder inline = new StringBuilder();
        for (Node n : parent.childNodes()) {
            if (n instanceof TextNode t) {
                inline.append(t.getWholeText().replace('\n', ' ').replace('\r', ' ')); // a line break in the source is just white space
            } else if (n instanceof Element e) {
                String tag = e.normalName();
                if (SKIP.contains(tag)) continue;
                if (tag.equals("br")) { inline.append('\n'); continue; }
                if (isHeading(tag)) { flush(inline, out); add(out, headingKind(tag), e.wholeText()); continue; }
                if (tag.equals("p")) { flush(inline, out); walk(e, out); continue; }
                if (tag.equals("li")) { flush(inline, out); add(out, PdfBlock.Kind.BULLET, e.wholeText()); continue; }
                if (tag.equals("tr")) { flush(inline, out); row(e, out); continue; }
                if (BLOCK.contains(tag)) { flush(inline, out); walk(e, out); continue; }
                inline.append(e.wholeText()); // inline element: span, b, i, td outside a row ...
            }
        }
        flush(inline, out);
    }

    private static void row(Element tr, List<PdfBlock> out) {
        List<String> cells = new ArrayList<>();
        for (Element c : tr.children()) {
            if (c.normalName().equals("td") || c.normalName().equals("th")) {
                String t = clean(c.wholeText());
                if (!t.isEmpty()) cells.add(t);
            }
        }
        if (!cells.isEmpty()) out.add(new PdfBlock(PdfBlock.Kind.ROW, String.join("  |  ", cells)));
    }

    private static void flush(StringBuilder inline, List<PdfBlock> out) {
        for (String line : inline.toString().split("\n")) add(out, PdfBlock.Kind.PARAGRAPH, line);
        inline.setLength(0);
    }

    private static void add(List<PdfBlock> out, PdfBlock.Kind kind, String text) {
        String t = clean(text);
        if (!t.isEmpty()) out.add(new PdfBlock(kind, t));
    }

    /** Collapses white space (also non-breaking spaces) and drops control characters. */
    static String clean(String s) {
        if (s == null) return "";
        return s.replace('\u00a0', ' ').replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").replaceAll("\\s+", " ").trim();
    }

    private static boolean isHeading(String tag) { return tag.length() == 2 && tag.charAt(0) == 'h' && Character.isDigit(tag.charAt(1)); }

    private static PdfBlock.Kind headingKind(String tag) {
        return switch (tag) { case "h1" -> PdfBlock.Kind.H1; case "h2" -> PdfBlock.Kind.H2; default -> PdfBlock.Kind.H3; };
    }
}
