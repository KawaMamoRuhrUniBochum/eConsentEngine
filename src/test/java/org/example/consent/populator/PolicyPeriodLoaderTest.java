package org.example.consent.populator;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PolicyPeriodLoader")
class PolicyPeriodLoaderTest {

    private static PolicyPeriodRegistry parse(String json) throws IOException {
        return PolicyPeriodLoader.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("the shipped rules load: 38 policies, 5 and 30 years")
    void loadsDefaultFile() {
        PolicyPeriodRegistry r = PolicyPeriodLoader.loadDefault();
        assertEquals(38, r.size());
        assertEquals(5, r.getByCode("2.16.840.1.113883.3.1937.777.24.5.3.6").getDurationYears());   // MDAT erheben
        assertEquals(30, r.getByCode("2.16.840.1.113883.3.1937.777.24.5.3.2").getDurationYears());  // IDAT erheben
        assertEquals(5, r.getByCode("2.16.840.1.113883.3.1937.777.24.5.3.15").getDurationYears());  // KKDAT 5J prospektiv uebertragen
        assertEquals(30, r.getByCode("2.16.840.1.113883.3.1937.777.24.5.3.20").getDurationYears()); // BIOMAT lagern verarbeiten
        r.codes().forEach(c -> assertTrue(r.getByCode(c).getInclusiveEndDay()));
    }

    @Test
    @DisplayName("a valid small file loads")
    void loadsSmallFile() throws Exception {
        PolicyPeriodRegistry r = parse("[{\"code\":\"1.2\",\"display\":\"x\",\"durationYears\":5,\"inclusiveEndDay\":true}]");
        assertEquals(1, r.size());
    }

    @Test
    @DisplayName("a misspelled field is rejected instead of silently ignored")
    void unknownFieldRejected() {
        assertThrows(IOException.class,
                () -> parse("[{\"code\":\"1.2\",\"durationYears\":5,\"inclusiveEndDays\":true}]"));
    }

    @Test
    @DisplayName("a missing field is rejected")
    void missingFieldRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse("[{\"code\":\"1.2\",\"durationYears\":5}]"));
    }

    @Test
    @DisplayName("a duplicate code in the file is rejected")
    void duplicateRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse(
                "[{\"code\":\"1.2\",\"durationYears\":5,\"inclusiveEndDay\":true},"
                        + "{\"code\":\"1.2\",\"durationYears\":30,\"inclusiveEndDay\":true}]"));
    }

    @Test
    @DisplayName("broken JSON and a missing resource are IOExceptions")
    void ioProblems() {
        assertThrows(IOException.class, () -> parse("[{"));
        assertThrows(IOException.class, () -> PolicyPeriodLoader.loadFromClasspath("does-not-exist.json"));
    }
}
