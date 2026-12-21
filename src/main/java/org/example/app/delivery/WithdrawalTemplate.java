package org.example.app.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A gICS withdrawal template (type REVOCATION) read from its exchange format file: the key "domain;name;version",
 * every module of it in order, and the policies each module covers. Used to send a Widerruf to gICS.
 */
public final class WithdrawalTemplate {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A module of the withdrawal template; policies are "domain;name;version" keys, empty for a text-only module. */
    public record Module(String key, Set<String> policies) { }

    private final String key;
    private final List<Module> modules;

    public WithdrawalTemplate(String key, List<Module> modules) {
        this.key = key;
        this.modules = List.copyOf(modules);
    }

    public String key() { return key; }
    public List<Module> modules() { return modules; }

    public static WithdrawalTemplate load(Path file) throws IOException {
        return parse(Files.readString(file), file.toString());
    }

    /** @throws IllegalArgumentException if the text is not an exchange format file with exactly one REVOCATION template */
    public static WithdrawalTemplate parse(String json, String origin) {
        JsonNode root;
        try { root = JSON.readTree(json); } catch (IOException e) { throw new IllegalArgumentException(origin + " is not readable JSON: " + e.getMessage()); }
        JsonNode template = null;
        for (JsonNode t : root.path("templatesConsentTemplate")) {
            if (!"REVOCATION".equals(t.path("type").asText(""))) continue;
            if (template != null) throw new IllegalArgumentException(origin + " holds more than one withdrawal template");
            template = t;
        }
        if (template == null) throw new IllegalArgumentException(origin + " has no template of type REVOCATION");
        String key = key(template);
        if (key == null) throw new IllegalArgumentException(origin + ": the withdrawal template has no domain, name or version");

        Map<String, Set<String>> policiesOf = new LinkedHashMap<>();
        for (JsonNode m : root.path("modulesConsentModule")) {
            String mk = key(m);
            if (mk == null) continue;
            Set<String> ps = new LinkedHashSet<>();
            m.path("policiesAssignedConsentPolicy").forEach((p) -> { String pk = p.path("policyKey").asText(""); if (!pk.isBlank()) ps.add(pk); });
            policiesOf.put(mk, ps);
        }
        List<JsonNode> refs = new ArrayList<>();
        template.path("modulesAssignedConsentModule").forEach(refs::add);
        refs.sort(Comparator.comparingInt(r -> r.path("orderNumber").asInt(0)));
        List<Module> modules = new ArrayList<>();
        for (JsonNode r : refs) {
            String mk = r.path("moduleKey").asText("");
            if (mk.isBlank()) continue;
            modules.add(new Module(mk, policiesOf.getOrDefault(mk, Set.of())));
        }
        if (modules.isEmpty()) throw new IllegalArgumentException(origin + ": the withdrawal template has no modules");
        return new WithdrawalTemplate(key, modules);
    }

    /** The module states for a withdrawal: WITHDRAWN where the module covers a withdrawn policy (all of them when {@code all}). */
    public Map<String, String> states(Set<String> withdrawnPolicies, boolean all) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Module m : modules) {
            boolean hit = !m.policies().isEmpty() && (all || m.policies().stream().anyMatch(withdrawnPolicies::contains));
            out.put(m.key(), hit ? "WITHDRAWN" : "NOT_CHOSEN");
        }
        return out;
    }

    /** True when at least one module is WITHDRAWN in the given states. */
    public static boolean withdrawsSomething(Map<String, String> states) { return states.containsValue("WITHDRAWN"); }

    private static String key(JsonNode n) {
        String d = text(n, "domainName"), name = text(n, "name"), v = text(n, "version");
        return d == null || name == null || v == null ? null : d + ";" + name + ";" + v;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.has(field) ? n.get(field) : n.get(Character.toUpperCase(field.charAt(0)) + field.substring(1));
        return v == null || v.isNull() ? null : v.asText();
    }
}
