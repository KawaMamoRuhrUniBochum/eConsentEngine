package org.example.app.service;

import org.example.app.store.InMemoryFormVersionStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The upload check with the real engine and the real validator: bundled templates and profiles
 * are uploaded, garbage is not. Each accepted case builds a full engine, so this takes a while.
 */
@DisplayName("Upload and dry run with the real engine")
class FormUploadIntegrationTest {

    private static final String T_17 = "2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json";
    private static final String T_16 = "2023-05-12-MII-BroadConsent-1.6.d.json";
    private static final String P_108 = "Profile_MII_Consent_Einwilligung_2025.json";
    private static final String P_109 = "MII_PR_Consent_Einwilligung.json";
    private static final String P_110 = "MII_PR_Consent_Einwilligung_1.1.0.json";

    private final InMemoryFormVersionStore store = new InMemoryFormVersionStore();
    private final FormVersionService versions =
            new FormVersionService(store, Clock.systemUTC(), () -> UUID.randomUUID().toString());
    private final FormUploadService service =
            new FormUploadService(versions, new PopulatorFormRuntime(), Clock.systemUTC());

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = FormUploadIntegrationTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, "missing test resource " + name);
            return in.readAllBytes();
        }
    }

    @ParameterizedTest(name = "{0} with {1}")
    @CsvSource({
            T_17 + "," + P_109,
            T_16 + "," + P_109,
            T_17 + "," + P_108,
            T_17 + "," + P_110
    })
    @DisplayName("bundled template and profile pass the dry run and become ACTIVE")
    void bundledPairsAreAccepted(String template, String profile) throws IOException {
        UploadResult r = service.upload(resource(template), resource(profile), null, "Bundled MII template as published", "test");
        assertTrue(r.version().isActive());
        assertNotNull(r.version().getPlaceholderConfirmation(), "the official text has placeholders, so the reason is stored");
        assertEquals(2, r.dryRuns().size());
        assertTrue(r.questions() > 0);
        assertEquals(1, versions.listActive().size());
    }

    @Test
    @DisplayName("a JSON file that is not a StructureDefinition is rejected as profile, nothing stored")
    void wrongProfileType() throws IOException {
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () ->
                service.upload(resource(T_16), "{\"resourceType\":\"Patient\"}".getBytes(StandardCharsets.UTF_8), null));
        assertTrue(e.getProblems().stream().anyMatch(p -> p.stage().equals("engine")), e.getProblems().toString());
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("a JSON file that is not an exchange format definition is rejected as template")
    void wrongTemplate() throws IOException {
        FormCheckFailedException e = assertThrows(FormCheckFailedException.class, () ->
                service.upload("{\"foo\":1}".getBytes(StandardCharsets.UTF_8), resource(P_109), null));
        assertTrue(e.getProblems().stream().anyMatch(p -> p.stage().equals("template")), e.getProblems().toString());
        assertTrue(store.findAll().isEmpty());
    }
}
