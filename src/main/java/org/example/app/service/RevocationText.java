package org.example.app.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The wording of a Widerruf as it is printed in the PDF (the tablet shows the same sentences while the patient chooses).
 * The text is fixed here, not taken from the template, because the template only knows consent and not withdrawal.
 * Have it checked by your data protection officer before real use.
 */
public final class RevocationText {
    private RevocationText() { }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

    /** What the patient signs. `revokedNames` are the readable names of the withdrawn questions; `all` = nothing stays. */
    public record Statement(List<String> paragraphs, List<String> revokedNames, boolean all) {
        /** Plain text, paragraphs and names separated by line breaks. This is what the SHA-256 in the PDF footer covers. */
        public String plain() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < paragraphs.size(); i++) {
                if (i > 0) b.append('\n');
                b.append(paragraphs.get(i));
                if (i == 0) for (String n : revokedNames) b.append("\n- ").append(n);
            }
            return b.toString();
        }

        /** The same as simple HTML for the PDF text blocks. */
        public String html() {
            StringBuilder b = new StringBuilder();
            b.append("<p>").append(esc(paragraphs.get(0))).append("</p><ul>");
            for (String n : revokedNames) b.append("<li>").append(esc(n)).append("</li>");
            b.append("</ul>");
            for (int i = 1; i < paragraphs.size(); i++) b.append("<p>").append(esc(paragraphs.get(i))).append("</p>");
            return b.toString();
        }
    }

    public static Statement of(Instant originalSignedAt, String originalConsentId, List<String> revokedNames, boolean all) {
        String when = originalSignedAt == null ? "" : originalSignedAt.atZone(ZONE).format(DAY);
        List<String> p = new ArrayList<>();
        p.add((all ? "Ich widerrufe hiermit meine gesamte Einwilligung" : "Ich widerrufe hiermit meine Einwilligung für die folgenden Bereiche")
                + (when.isEmpty() ? "" : " vom " + when) + " (Einwilligung Nr. " + originalConsentId + ")"
                + (all ? ", für die Zukunft." : ", für die Zukunft:"));
        p.add("Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.");
        if (!all) p.add("Meine übrigen Einwilligungen bleiben unverändert bestehen.");
        return new Statement(List.copyOf(p), all ? List.of() : List.copyOf(revokedNames), all);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
