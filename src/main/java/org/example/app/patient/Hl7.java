package org.example.app.patient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The small part of HL7 v2 that a patient search needs: build a QBP^Q22 query (IHE PDQ) and read the PID segments of the answer.
 * The answer may be an RSP^K22, but any message that contains PID segments is accepted, because every Mirth channel answers a little differently.
 */
public final class Hl7 {
    private Hl7() { }

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** Escapes a value for the default encoding characters |^~\&. Control characters are dropped. */
    public static String escape(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '|' -> b.append("\\F\\");
                case '^' -> b.append("\\S\\");
                case '&' -> b.append("\\T\\");
                case '~' -> b.append("\\R\\");
                case '\\' -> b.append("\\E\\");
                case '\r', '\n', '\u000b', '\u001c' -> { }
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    public static String unescape(String s) {
        if (s == null || s.indexOf('\\') < 0) return s == null ? "" : s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                int end = s.indexOf('\\', i + 1);
                if (end > i) {
                    String code = s.substring(i + 1, end);
                    String rep = switch (code) {
                        case "F" -> "|"; case "S" -> "^"; case "T" -> "&"; case "R" -> "~"; case "E" -> "\\";
                        case "X0A" -> " "; case "X0D" -> " ";
                        default -> null;
                    };
                    if (rep != null) { b.append(rep); i = end; continue; }
                }
            }
            b.append(c);
        }
        return b.toString();
    }

    /** The query message, segments separated by CR. */
    public static String buildQuery(PatientQuery q, PatientSettings s, String messageId, LocalDateTime now) {
        List<String> criteria = new ArrayList<>();
        if (q.caseNumber() != null) {
            criteria.add(s.caseNumberQueryField() + "^" + escape(q.caseNumber()));
        } else {
            criteria.add("@PID.5.1.1^" + escape(q.familyName()));
            if (q.givenName() != null) criteria.add("@PID.5.2^" + escape(q.givenName()));
            criteria.add("@PID.7^" + q.birthDate().format(D));
        }
        String msh = String.join("|", "MSH", "^~\\&", escape(s.sendingApplication()), escape(s.sendingFacility()),
                escape(s.receivingApplication()), escape(s.receivingFacility()), now.format(TS), "", "QBP^Q22^QBP_Q21",
                escape(messageId), "P", "2.5");
        String qpd = "QPD|IHE PDQ Query|" + escape(messageId) + "|" + String.join("~", criteria);
        String rcp = "RCP|I|" + s.maxResults() + "^RD";
        return msh + "\r" + qpd + "\r" + rcp + "\r";
    }

    /** What the answer said. */
    public record Parsed(List<PatientRecord> patients, boolean truncated) { }

    public static Parsed parseResponse(String message, PatientSettings s) throws PatientLookupException {
        if (message == null || message.isBlank()) throw new PatientLookupException("The hospital system sent an empty answer");
        String[] lines = message.replace("\r\n", "\r").replace('\n', '\r').split("\r");
        if (lines.length == 0 || !lines[0].startsWith("MSH") || lines[0].length() < 8) throw new PatientLookupException("The answer is not an HL7 message");
        char fs = lines[0].charAt(3);
        String fsRe = java.util.regex.Pattern.quote(String.valueOf(fs));
        char compSep = lines[0].charAt(4);
        char repSep = lines[0].charAt(5);

        List<PatientRecord> out = new ArrayList<>();
        String[] pidFields = null; // the last PID, waiting for its PV1
        boolean any = false;
        for (String line : lines) {
            if (line.length() < 3) continue;
            String seg = line.substring(0, 3);
            String[] f = line.split(fsRe, -1);
            switch (seg) {
                case "MSA" -> {
                    String code = field(f, 1);
                    if (!code.isEmpty() && !code.equals("AA") && !code.equals("CA")) {
                        throw new PatientLookupException("The hospital system refused the query (" + code + (field(f, 3).isEmpty() ? "" : ": " + safe(unescape(field(f, 3)))) + ")");
                    }
                }
                case "ERR" -> {
                    String text = errorText(f, compSep);
                    throw new PatientLookupException("The hospital system reported an error" + (text.isEmpty() ? "" : ": " + safe(text)));
                }
                case "QAK" -> {
                    String status = comp(field(f, 2), compSep, 1);
                    if (status.equals("AE") || status.equals("AR")) throw new PatientLookupException("The hospital system could not run the query (" + status + ")");
                }
                case "PID" -> {
                    if (pidFields != null) out.add(toRecord(pidFields, null, s, compSep, repSep));
                    pidFields = f; any = true;
                }
                case "PV1" -> {
                    if (pidFields != null) { out.add(toRecord(pidFields, f, s, compSep, repSep)); pidFields = null; }
                }
                default -> { }
            }
        }
        if (pidFields != null) out.add(toRecord(pidFields, null, s, compSep, repSep));
        out.removeIf(p -> p == null);
        boolean truncated = out.size() > s.maxResults();
        if (truncated) out = new ArrayList<>(out.subList(0, s.maxResults()));
        return new Parsed(out, truncated);
    }

    private static PatientRecord toRecord(String[] pid, String[] pv1, PatientSettings s, char comp, char rep) {
        String id = "";
        for (String ident : field(pid, 3).split(java.util.regex.Pattern.quote(String.valueOf(rep)), -1)) {
            String value = unescape(comp(ident, comp, 1));
            if (value.isEmpty()) continue;
            String type = comp(ident, comp, 5);
            if (s.identifierType() == null || s.identifierType().isBlank()) { id = value; break; }
            if (s.identifierType().equalsIgnoreCase(type)) { id = value; break; }
        }
        if (id.isEmpty()) return null; // without an identifier the patient cannot be used
        String name = field(pid, 5).split(java.util.regex.Pattern.quote(String.valueOf(rep)), -1)[0];
        String family = unescape(comp(comp(name, comp, 1), '&', 1));
        String given = unescape(comp(name, comp, 2));
        LocalDate dob = parseDate(field(pid, 7));
        String sex = unescape(field(pid, 8));
        String caseNo = pv1 != null ? unescape(comp(field(pv1, 19), comp, 1)) : "";
        if (caseNo.isEmpty()) caseNo = unescape(comp(field(pid, 18), comp, 1));
        return new PatientRecord(id, caseNo.isEmpty() ? null : caseNo, family, given, dob, sex.isEmpty() ? null : sex);
    }

    static LocalDate parseDate(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.length() < 8) return null;
        try { return LocalDate.parse(v.substring(0, 8), D); } catch (RuntimeException e) { return null; }
    }

    private static String errorText(String[] f, char comp) {
        String t = comp(field(f, 3), comp, 2);          // ERR-3 code text
        if (t.isEmpty()) t = comp(field(f, 3), comp, 1);
        if (t.isEmpty()) t = unescape(field(f, 8));      // ERR-8 user message
        return unescape(t);
    }

    /** HL7 numbers fields from 1; for MSH the separator itself is field 1, so the array index equals the field number there too. */
    private static String field(String[] f, int n) { return n < f.length ? f[n] : ""; }

    private static String comp(String value, char sep, int n) {
        if (value == null) return "";
        String[] parts = value.split(java.util.regex.Pattern.quote(String.valueOf(sep)), -1);
        return n - 1 < parts.length ? parts[n - 1] : "";
    }

    /** Error texts come from another system: shorten and drop control characters before they reach the screen and the log. */
    private static String safe(String s) {
        String t = s.replaceAll("[\\p{Cntrl}]", " ").trim();
        return t.length() > 200 ? t.substring(0, 200) + "..." : t;
    }
}
