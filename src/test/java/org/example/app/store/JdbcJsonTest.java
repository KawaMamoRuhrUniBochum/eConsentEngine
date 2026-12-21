package org.example.app.store;

import org.example.app.domain.PolicyValidity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The JSON of the validity column. Needs no database. */
class JdbcJsonTest {

    @Test
    @DisplayName("validity: round trip, incomplete rows, and no helper properties in the JSON")
    void validityRoundTrip() throws Exception {
        List<PolicyValidity> in = List.of(
                new PolicyValidity("2.16.1", "Alpha", 30, true, List.of("M1", "M2"), PolicyValidity.CATALOG),
                new PolicyValidity("2.16.2", null, null, null, List.of(), PolicyValidity.MISSING));
        String json = org.example.app.store.jdbc.JdbcJsonAccess.validityJson(in);
        assertFalse(json.contains("complete"), json);
        List<PolicyValidity> out = org.example.app.store.jdbc.JdbcJsonAccess.validityOf(json);
        assertEquals(in, out);
        assertNull(out.get(1).durationYears());
        assertTrue(out.get(0).isComplete());
        assertFalse(out.get(1).isComplete());
    }

    @Test
    @DisplayName("validity: JSON written by an earlier version (with an extra field) can still be read")
    void toleratesExtraFields() throws Exception {
        String old = "[{\"code\":\"A\",\"display\":\"Alpha\",\"durationYears\":5,\"inclusiveEndDay\":false,\"modules\":[],\"source\":\"ENTERED\",\"complete\":true}]";
        List<PolicyValidity> out = org.example.app.store.jdbc.JdbcJsonAccess.validityOf(old);
        assertEquals(1, out.size());
        assertEquals(5, out.get(0).durationYears());
        assertFalse(out.get(0).inclusiveEndDay());
    }

    @Test
    @DisplayName("submission: answers, signature and times survive the JSON")
    void submissionRoundTrip() throws Exception {
        var sub = new org.example.consent.submission.TabletSubmission();
        sub.setIdempotencyKey("k1");
        sub.getAnswers().put("MII;A;1", org.example.consent.submission.Answer.YES);
        sub.getAnswers().put("MII;B;1", org.example.consent.submission.Answer.NO);
        sub.setSignedAt(java.time.Instant.parse("2026-12-19T10:00:00Z"));
        var sig = new org.example.consent.submission.SignaturePayload();
        sig.setSignerName("Max"); sig.setFormat("image/png"); sig.setImageBase64("AAEC");
        sub.setSignature(sig);
        String json = org.example.app.store.jdbc.JdbcJsonAccess.submissionJson(sub);
        var back = org.example.app.store.jdbc.JdbcJsonAccess.submissionOf(json);
        assertEquals("k1", back.getIdempotencyKey());
        assertEquals(sub.getAnswers(), back.getAnswers());
        assertEquals(sub.getSignedAt(), back.getSignedAt());
        assertEquals("AAEC", back.getSignature().getImageBase64());
        assertEquals("Max", back.getSignature().getSignerName());
        assertNull(back.getSecondSignature());
        var second = new org.example.consent.submission.SignaturePayload();
        second.setSignerName("Erika"); second.setFormat("image/png"); second.setImageBase64("AwQF");
        sub.setSecondSignature(second);
        var back2 = org.example.app.store.jdbc.JdbcJsonAccess.submissionOf(org.example.app.store.jdbc.JdbcJsonAccess.submissionJson(sub));
        assertEquals("Erika", back2.getSecondSignature().getSignerName());
        assertEquals("AwQF", back2.getSecondSignature().getImageBase64());
        assertEquals("Max", back2.getSignature().getSignerName());
    }
}
