package org.example.consent.populator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.consent.model.PolicyPeriod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Loads policy-validity-rules.json. Unknown fields are rejected, so a misspelled
 * "inclusiveEndDay" cannot silently fall back to a default.
 */
public final class PolicyPeriodLoader {

    public static final String DEFAULT_RESOURCE = "policy-validity-rules.json";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PolicyPeriodLoader() { }

    /** The rules shipped with the engine (src/main/resources). */
    public static PolicyPeriodRegistry loadDefault() {
        try {
            return loadFromClasspath(DEFAULT_RESOURCE);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + DEFAULT_RESOURCE + ": " + e.getMessage(), e);
        }
    }

    public static PolicyPeriodRegistry loadFromClasspath(String resource) throws IOException {
        try (InputStream in = PolicyPeriodLoader.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Resource not found on classpath: " + resource);
            return load(in);
        }
    }

    public static PolicyPeriodRegistry loadFromFile(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return load(in);
        }
    }

    public static PolicyPeriodRegistry load(InputStream in) throws IOException {
        PolicyPeriod[] rules = MAPPER.readValue(in, PolicyPeriod[].class);
        return PolicyPeriodRegistry.of(Arrays.asList(rules));
    }
}
