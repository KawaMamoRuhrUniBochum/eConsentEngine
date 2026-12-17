package org.example.app.pdf;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("HtmlToBlocks: consent text to plain blocks")
class HtmlToBlocksTest {

    private static List<String> texts(String html) { return HtmlToBlocks.convert(html).stream().map(PdfBlock::text).toList(); }

    @Test
    @DisplayName("headings, paragraphs, list items and table rows become separate blocks in order")
    void structure() {
        List<PdfBlock> b = HtmlToBlocks.convert("<h3>1. Titel</h3><p>Erster <b>fette</b> Satz.</p><ul><li>Punkt A</li><li>Punkt B</li></ul>"
                + "<table><tr><td>Zelle 1</td><td>Zelle 2</td></tr></table>");
        assertEquals(List.of(PdfBlock.Kind.H3, PdfBlock.Kind.PARAGRAPH, PdfBlock.Kind.BULLET, PdfBlock.Kind.BULLET, PdfBlock.Kind.ROW),
                b.stream().map(PdfBlock::kind).toList());
        assertEquals("Erster fette Satz.", b.get(1).text());
        assertEquals("Zelle 1  |  Zelle 2", b.get(4).text());
    }

    @Test
    @DisplayName("white space and non-breaking spaces are collapsed")
    void whitespace() {
        assertEquals(List.of("a b c"), texts("<p>  a \n\u00a0 b\t c  </p>"));
    }

    @Test
    @DisplayName("text directly inside a div and line breaks become paragraphs")
    void divText() {
        assertEquals(List.of("vor", "nach", "Absatz"), texts("<div>vor<br>nach<p>Absatz</p></div>"));
    }

    @Test
    @DisplayName("scripts, styles and images never reach the PDF text")
    void hostile() {
        List<String> t = texts("<p>ok</p><script>alert(1)</script><style>p{}</style><img src=x alt='bild'><div><script>x</script>auch ok</div>");
        assertEquals(List.of("ok", "auch ok"), t);
    }

    @Test
    @DisplayName("empty, blank and null input give no blocks")
    void empty() {
        assertTrue(HtmlToBlocks.convert(null).isEmpty());
        assertTrue(HtmlToBlocks.convert("  ").isEmpty());
        assertTrue(HtmlToBlocks.convert("<p> </p><div></div>").isEmpty());
    }

    @Test
    @DisplayName("umlauts and special characters are kept")
    void umlauts() {
        assertEquals(List.of("Größe – Ärzte & „Zitat“"), texts("<p>Gr&ouml;&szlig;e &ndash; &Auml;rzte &amp; &bdquo;Zitat&ldquo;</p>"));
    }
}
