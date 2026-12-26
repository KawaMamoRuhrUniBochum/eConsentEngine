package org.example.app.store.jdbc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.app.domain.PlaceholderConfirmation;

import java.time.Instant;

/** The placeholder confirmation as the JSON text of the column placeholder_confirmation (null = none). */
final class PlaceholderJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PlaceholderJson() { }

    static String write(PlaceholderConfirmation c) {
        if (c == null) return null;
        ObjectNode o = JSON.createObjectNode();
        o.put("reason", c.reason());
        o.put("by", c.by());
        o.put("at", c.at() == null ? null : c.at().toString());
        o.put("count", c.count());
        return o.toString();
    }

    static PlaceholderConfirmation read(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            JsonNode o = JSON.readTree(text);
            return new PlaceholderConfirmation(o.path("reason").asText(""), o.path("by").asText(""),
                    o.hasNonNull("at") ? Instant.parse(o.get("at").asText()) : null, o.path("count").asInt(0));
        } catch (java.io.IOException | RuntimeException e) {
            throw new Db.StorageException("The placeholder confirmation cannot be read: " + e.getMessage(), e);
        }
    }
}
