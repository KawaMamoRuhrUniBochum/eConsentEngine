package org.example.app.service;

import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.consent.populator.PolicyPeriodLoader;
import org.example.consent.populator.PolicyPeriodRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("TemplatePolicyScanner (bundled templates)")
class TemplatePolicyScannerTest {

    private static List<TemplatePolicyScanner.TemplatePolicy> scan(String resource, String key) throws Exception {
        try (InputStream in = TemplatePolicyScannerTest.class.getClassLoader().getResourceAsStream(resource)) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            ExchangeFormatDefinition def = new ConsentTemplateLoader().loadFromString(json);
            return TemplatePolicyScanner.scan(def, key);
        }
    }

    @Test
    @DisplayName("finds the policies of the bundled template, each once, and the bundled catalog covers them all")
    void bundledTemplateIsCovered() throws Exception {
        String json;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json")) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String key = new FormUploadServiceKeys().first(json);
        List<TemplatePolicyScanner.TemplatePolicy> found = scan("2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json", key);
        assertFalse(found.isEmpty());
        assertEquals(found.size(), new HashSet<>(found.stream().map(TemplatePolicyScanner.TemplatePolicy::code).toList()).size());
        PolicyPeriodRegistry defaults = PolicyPeriodLoader.loadDefault();
        for (TemplatePolicyScanner.TemplatePolicy p : found) {
            assertTrue(defaults.find(p.code()).isPresent(), "no default for " + p.code());
            assertFalse(p.modules().isEmpty());
        }
    }

    @Test
    @DisplayName("an unknown template key gives no policies")
    void unknownKey() throws Exception {
        assertTrue(scan("2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json", "x;y;1").isEmpty());
    }

    /** Reads the first template key like the upload service does. */
    private static final class FormUploadServiceKeys {
        String first(String json) throws Exception {
            var t = new ConsentTemplateLoader().loadFromString(json).getTemplatesConsentTemplate().get(0);
            return t.getDomainName() + ";" + t.getName() + ";" + t.getVersion();
        }
    }
}
