package org.example.app.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds text in a template (gICS exchange format) that the hospital still has to fill in or decide: the MII templates come with
 * placeholders such as "[der/dem Träger der Biobank]", passages "[falls zutreffend: ...]", red marked text and notes like
 * "NUMMERIERUNG ANPASSEN". A consent text with such leftovers must not reach a patient.
 */
public final class PlaceholderScanner {

    /** kind: PLACEHOLDER (text in brackets), CHOICE (bracket with "falls zutreffend": keep or delete), RED (red marked text), NOTE (a note for the editor). */
    public record Finding(String kind, String where, String text) { }

    public static final int MIN_REASON_LENGTH = 10;
    private static final int MAX_FINDINGS = 200;
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern BRACKET = Pattern.compile("\\[([^\\[\\]]{3,200})\\]");
    private static final Pattern CHOICE = Pattern.compile("(?i)falls\\s+zutreffend|if\\s+applicable");
    private static final Pattern RED = Pattern.compile("(?is)<(span|font|p|strong|b|em|i|u)\\b[^>]*?(?:color\\s*[:=]\\s*[\"']?\\s*(?:red|#f00\\b|#ff0000|rgb\\(\\s*255\\s*,\\s*0\\s*,\\s*0\\s*\\)))[^>]*>(.*?)</\\1>");
    private static final Pattern NOTE = Pattern.compile("(?i)\\b(NUMMERIERUNG\\s+ANPASSEN|ANPASSEN|TODO|FIXME|XXX+|bitte\\s+ergänzen|bitte\\s+anpassen|hier\\s+einfügen|hier\\s+eintragen|Platzhalter)\\b");
    private static final Set<String> TECHNICAL = Set.of("moduleKey", "policyKey", "policyKeys", "domainName", "version", "type",
            "converterString", "lang", "expirationProperties", "validFromProperties", "templateType", "key");

    private PlaceholderScanner() { }

    /**
     * @param templateKey "domain;name;version" of the template to look at (its own text and the modules it uses); null or not found: the whole file
     * @return the findings, at most 200, in the order of the file; empty if the JSON cannot be read
     */
    public static List<Finding> scan(String json, String templateKey) {
        List<Finding> out = new ArrayList<>();
        if (json == null || json.isBlank()) return out;
        try {
            JsonNode root = JSON.readTree(json);
            Map<String, JsonNode> modules = new LinkedHashMap<>();
            for (JsonNode m : root.path("modulesConsentModule")) modules.put(key(m), m);
            List<JsonNode> templates = new ArrayList<>();
            for (JsonNode t : root.path("templatesConsentTemplate")) if (templateKey == null || templateKey.equals(key(t))) templates.add(t);
            Set<String> seen = new HashSet<>();
            Set<String> usedModules = new java.util.LinkedHashSet<>();
            boolean wholeFile = templateKey == null || templates.isEmpty();
            if (wholeFile) for (JsonNode t : root.path("templatesConsentTemplate")) templates.add(t);
            for (JsonNode t : templates) {
                walk(t, "Vorlage " + nameOf(t), out, seen);
                if (!wholeFile) for (JsonNode r : t.path("modulesAssignedConsentModule")) usedModules.add(r.path("moduleKey").asText(""));
            }
            for (Map.Entry<String, JsonNode> e : modules.entrySet()) {
                if (!wholeFile && !usedModules.contains(e.getKey())) continue;
                walk(e.getValue(), "Modul " + nameOf(e.getValue()), out, seen);
            }
        } catch (Exception e) {
            // not readable: the other checks report that
        }
        return out.size() > MAX_FINDINGS ? List.copyOf(out.subList(0, MAX_FINDINGS)) : out;
    }

    /** The problems that block an activation: one summary line and one line per finding (at most 30). */
    public static List<CheckProblem> problems(List<Finding> found, String what) {
        List<CheckProblem> p = new ArrayList<>();
        p.add(new CheckProblem("placeholders", found.size() + " leftover placeholder(s) in " + what + ". Fix the text in gICS and upload a new version, "
                + "or confirm with a reason (at least " + MIN_REASON_LENGTH + " characters) that it may be used as it is."));
        for (int i = 0; i < found.size() && i < 30; i++) {
            Finding f = found.get(i);
            p.add(new CheckProblem("placeholders", f.where() + ": " + f.text()));
        }
        if (found.size() > 30) p.add(new CheckProblem("placeholders", "... and " + (found.size() - 30) + " more"));
        return p;
    }

    /** Throws FormCheckFailedException unless there is nothing found or a usable reason. */
    public static void require(List<Finding> found, String what, String reason) {
        if (found.isEmpty()) return;
        if (reason == null || reason.trim().length() < MIN_REASON_LENGTH) throw new FormCheckFailedException(problems(found, what));
    }

    private static void walk(JsonNode n, String where, List<Finding> out, Set<String> seen) {
        if (n.isTextual()) { analyse(n.asText(), where, out, seen); return; }
        if (n.isArray()) { n.forEach(c -> walk(c, where, out, seen)); return; }
        if (n.isObject()) {
            n.fields().forEachRemaining(e -> { if (!TECHNICAL.contains(e.getKey())) walk(e.getValue(), where, out, seen); });
        }
    }

    private static void analyse(String raw, String where, List<Finding> out, Set<String> seen) {
        if (raw == null || raw.length() < 3) return;
        String plain = plain(raw);
        Matcher b = BRACKET.matcher(plain);
        while (b.find()) {
            String text = b.group(1).trim();
            add(out, seen, CHOICE.matcher(text).find() ? "CHOICE" : "PLACEHOLDER", where, "[" + text + "]");
        }
        Matcher r = RED.matcher(raw);
        while (r.find()) {
            String text = plain(r.group(2));
            String n = norm(where, text).substring(where.length() + 1);
            boolean covered = out.stream().anyMatch(f -> f.where().equals(where) && norm(where, f.text()).substring(where.length() + 1).contains(n));
            if (text.length() >= 2 && text.length() <= 300 && !covered && !seen.contains(norm(where, text))) add(out, seen, "RED", where, text);
        }
        Matcher n = NOTE.matcher(plain);
        while (n.find()) {
            int a = Math.max(0, n.start() - 30), z = Math.min(plain.length(), n.end() + 30);
            String text = plain.substring(a, z).trim();
            boolean insideBracket = false;
            Matcher bb = BRACKET.matcher(plain);
            while (bb.find()) if (n.start() >= bb.start() && n.end() <= bb.end()) insideBracket = true;
            if (!insideBracket) add(out, seen, "NOTE", where, text);
        }
    }

    private static void add(List<Finding> out, Set<String> seen, String kind, String where, String text) {
        if (out.size() > MAX_FINDINGS) return;
        if (seen.add(norm(where, text))) out.add(new Finding(kind, where, text.length() > 200 ? text.substring(0, 200) + "..." : text));
    }

    private static String norm(String where, String text) {
        return where + "|" + text.replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    static String plain(String html) {
        String s = html.replaceAll("(?is)<br\\s*/?>", " ").replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String key(JsonNode n) {
        String d = text(n, "domainName"), name = text(n, "name"), v = text(n, "version");
        return d == null || name == null || v == null ? "" : d + ";" + name + ";" + v;
    }

    private static String nameOf(JsonNode n) {
        String name = text(n, "name");
        return name == null ? "?" : name;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.has(field) ? n.get(field) : n.get(Character.toUpperCase(field.charAt(0)) + field.substring(1));
        return v == null || v.isNull() ? null : v.asText();
    }
}
