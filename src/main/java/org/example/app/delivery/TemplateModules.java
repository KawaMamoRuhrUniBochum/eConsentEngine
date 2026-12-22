package org.example.app.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.app.delivery.DeliveryPayload.ModuleRef;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lists every module of a template in gICS exchange format (also the text-only ones), in the order of the template.
 * gICS wants a state for each of them when a consent is recorded.
 */
public final class TemplateModules {
    private static final ObjectMapper JSON = new ObjectMapper();

    private TemplateModules() { }

    /** @return the modules of the template with the given key; empty if the JSON cannot be read or has no such template */
    public static List<ModuleRef> of(String templateJson, String templateKey) {
        if (templateJson == null || templateKey == null) return List.of();
        try {
            JsonNode root = JSON.readTree(templateJson);
            Map<String, Boolean> hasPolicies = new HashMap<>();
            for (JsonNode m : root.path("modulesConsentModule")) {
                String key = key(m);
                if (key != null) hasPolicies.put(key, m.path("policiesAssignedConsentPolicy").size() > 0);
            }
            for (JsonNode t : root.path("templatesConsentTemplate")) {
                if (!templateKey.equals(key(t))) continue;
                List<JsonNode> refs = new ArrayList<>();
                t.path("modulesAssignedConsentModule").forEach(refs::add);
                refs.sort(Comparator.comparingInt(r -> r.path("orderNumber").asInt(0)));
                List<ModuleRef> out = new ArrayList<>();
                for (JsonNode r : refs) {
                    String k = r.path("moduleKey").asText("");
                    if (!k.isBlank()) out.add(new ModuleRef(k, hasPolicies.getOrDefault(k, true)));
                }
                return List.copyOf(out);
            }
        } catch (Exception e) {
            // not readable: the caller falls back to the answered modules
        }
        return List.of();
    }

    /** The free text fields ("custom fields") of the template with the given key, in the order of the template. */
    public static List<DeliveryPayload.FreeTextDef> freeTexts(String templateJson, String templateKey) {
        if (templateJson == null || templateKey == null) return List.of();
        try {
            for (JsonNode t : JSON.readTree(templateJson).path("templatesConsentTemplate")) {
                if (!templateKey.equals(key(t))) continue;
                List<JsonNode> defs = new ArrayList<>();
                t.path("freetextConsentTemplateFreeText").forEach(defs::add);
                defs.sort(Comparator.comparingInt(d -> d.path("position").asInt(0)));
                List<DeliveryPayload.FreeTextDef> out = new ArrayList<>();
                for (JsonNode d : defs) {
                    String name = d.path("Name").asText(d.path("name").asText(""));
                    if (!name.isBlank()) out.add(new DeliveryPayload.FreeTextDef(name, d.path("type").asText("STRING"), d.path("converterString").asText("")));
                }
                return List.copyOf(out);
            }
        } catch (Exception e) {
            // not readable: no free texts
        }
        return List.of();
    }

    /** Module key to the keys of its policies, for every module in the file. */
    public static Map<String, java.util.List<String>> policiesByModule(String templateJson) {
        Map<String, java.util.List<String>> out = new HashMap<>();
        if (templateJson == null) return out;
        try {
            for (JsonNode m : JSON.readTree(templateJson).path("modulesConsentModule")) {
                String key = key(m);
                if (key == null) continue;
                java.util.List<String> ps = new ArrayList<>();
                m.path("policiesAssignedConsentPolicy").forEach((p) -> { String pk = p.path("policyKey").asText(""); if (!pk.isBlank()) ps.add(pk); });
                out.put(key, ps);
            }
        } catch (Exception e) {
            // not readable: no policies known
        }
        return out;
    }

    private static String key(JsonNode n) {
        String d = text(n, "domainName"), name = text(n, "name"), v = text(n, "version");
        return d == null || name == null || v == null ? null : d + ";" + name + ";" + v;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.has(field) ? n.get(field) : n.get(Character.toUpperCase(field.charAt(0)) + field.substring(1));
        return v == null || v.isNull() ? null : v.asText();
    }
}
