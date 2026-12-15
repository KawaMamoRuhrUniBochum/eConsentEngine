package org.example.consent.submission;

import org.example.consent.form.*;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.populator.ModuleDecision;
import org.example.consent.submission.SubmissionProblem.Code;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SubmissionMapper")
class SubmissionMapperTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final String INTRO = "D;Intro;1", MUST = "D;Must;1", OPT = "D;Opt;1";

    private final FormDefinition form = new FormDefinition("D;T;1", "", "", List.of(
            new FormBlock(BlockType.INFO, INTRO, "Intro", "", "", false, 0),
            new FormBlock(BlockType.QUESTION, MUST, "Must", "", "", true, 1),
            new FormBlock(BlockType.QUESTION, OPT, "Opt", "", "", false, 2)));

    private final SubmissionMapper mapper = new SubmissionMapper(CLOCK);
    private final SessionContext session = new SessionContext("Patient/1", "Organization/1")
            .institutionName("Klinik").patientName("Max Mustermann");

    private TabletSubmission valid() {
        TabletSubmission s = new TabletSubmission();
        s.setIdempotencyKey("k1");
        Map<String, Answer> a = new LinkedHashMap<>();
        a.put(MUST, Answer.YES);
        a.put(OPT, Answer.NO);
        s.setAnswers(a);
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Max Mustermann");
        sp.setFormat("png");
        sp.setImageBase64(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
        s.setSignature(sp);
        s.setSignedAt(NOW.minusSeconds(30));
        return s;
    }

    private SubmissionRejectedException reject(TabletSubmission s) {
        return assertThrows(SubmissionRejectedException.class, () -> mapper.toRequest(form, session, s));
    }

    @Test
    @DisplayName("a valid submission becomes a ConsentRequest with one decision per question")
    void happyPath() {
        ConsentRequest r = mapper.toRequest(form, session, valid());
        assertEquals("D;T;1", r.getTemplateKey());
        assertEquals("Patient/1", r.getPatientId());
        assertEquals("Organization/1", r.getOrganizationId());
        assertEquals("Klinik", r.getInstitutionName());
        assertEquals("Max Mustermann", r.getPatientName());
        assertEquals(2, r.getModuleDecisions().size());
        assertTrue(r.isModuleAccepted(MUST));
        assertTrue(r.isModuleDeclined(OPT));
    }

    @Test
    @DisplayName("info blocks get no decision")
    void noDecisionForInfo() {
        ConsentRequest r = mapper.toRequest(form, session, valid());
        assertNull(r.getDecisionForModule(INTRO));
    }

    @Test
    @DisplayName("the consent date is the signing time, the signature carries the image")
    void dateAndSignature() {
        TabletSubmission s = valid();
        ConsentRequest r = mapper.toRequest(form, session, s);
        assertEquals(Date.from(s.getSignedAt()), r.getConsentDate());
        assertArrayEquals(new byte[]{1, 2, 3}, r.getSignature().getImageData());
        assertEquals("png", r.getSignature().getFormat());
        assertEquals("Max Mustermann", r.getSignature().getSignerName());
        assertEquals(Date.from(s.getSignedAt()), r.getSignature().getSignedDate());
    }

    @Test
    @DisplayName("declining an optional question is fine")
    void optionalDeclinedOk() {
        assertDoesNotThrow(() -> mapper.toRequest(form, session, valid()));
    }

    @Test
    @DisplayName("no answer is rejected, it is not treated as NO")
    void missingAnswer() {
        TabletSubmission s = valid();
        s.getAnswers().remove(OPT);
        SubmissionRejectedException e = reject(s);
        assertTrue(e.has(Code.MISSING_ANSWER));
        assertEquals(OPT, e.getProblems().get(0).getModuleKey());
    }

    @Test
    @DisplayName("a declined mandatory question is rejected")
    void mandatoryDeclined() {
        TabletSubmission s = valid();
        s.getAnswers().put(MUST, Answer.NO);
        assertTrue(reject(s).has(Code.MANDATORY_DECLINED));
    }

    @Test
    @DisplayName("an answer for a module that is not in the form is rejected")
    void unknownQuestion() {
        TabletSubmission s = valid();
        s.getAnswers().put("D;Ghost;1", Answer.YES);
        assertTrue(reject(s).has(Code.UNKNOWN_QUESTION));
    }

    @Test
    @DisplayName("an answer for an info block is rejected")
    void answerForInfo() {
        TabletSubmission s = valid();
        s.getAnswers().put(INTRO, Answer.YES);
        assertTrue(reject(s).has(Code.ANSWER_FOR_INFO_BLOCK));
    }

    @Test
    @DisplayName("no signature, empty name, empty format, empty or broken image are rejected")
    void signatureChecks() {
        TabletSubmission s = valid();
        s.setSignature(null);
        assertTrue(reject(s).has(Code.SIGNATURE_MISSING));

        s = valid();
        s.getSignature().setSignerName("  ");
        assertTrue(reject(s).has(Code.SIGNER_NAME_MISSING));

        s = valid();
        s.getSignature().setFormat(null);
        assertTrue(reject(s).has(Code.SIGNATURE_FORMAT_MISSING));

        s = valid();
        s.getSignature().setImageBase64("");
        assertTrue(reject(s).has(Code.SIGNATURE_IMAGE_INVALID));

        s = valid();
        s.getSignature().setImageBase64("***not base64***");
        assertTrue(reject(s).has(Code.SIGNATURE_IMAGE_INVALID));
    }

    @Test
    @DisplayName("a missing signing time and a time in the future are rejected, small clock differences are not")
    void signedAtChecks() {
        TabletSubmission s = valid();
        s.setSignedAt(null);
        assertTrue(reject(s).has(Code.SIGNED_AT_MISSING));

        s = valid();
        s.setSignedAt(NOW.plus(Duration.ofHours(1)));
        assertTrue(reject(s).has(Code.SIGNED_AT_IN_FUTURE));

        TabletSubmission ok = valid();
        ok.setSignedAt(NOW.plus(Duration.ofMinutes(2)));
        assertDoesNotThrow(() -> mapper.toRequest(form, session, ok));
    }

    @Test
    @DisplayName("all problems are reported together")
    void collectsAllProblems() {
        TabletSubmission s = valid();
        s.getAnswers().clear();
        s.setSignature(null);
        s.setSignedAt(null);
        SubmissionRejectedException e = reject(s);
        assertTrue(e.has(Code.MISSING_ANSWER));
        assertTrue(e.has(Code.SIGNATURE_MISSING));
        assertTrue(e.has(Code.SIGNED_AT_MISSING));
        assertEquals(4, e.getProblems().size()); // two questions, signature, time
    }

    @Test
    @DisplayName("a session without patient or organization is rejected")
    void sessionChecks() {
        SubmissionRejectedException e = assertThrows(SubmissionRejectedException.class,
                () -> mapper.toRequest(form, new SessionContext(" ", null), valid()));
        assertTrue(e.has(Code.PATIENT_MISSING));
        assertTrue(e.has(Code.ORGANIZATION_MISSING));
    }

    @Test
    @DisplayName("decisions keep the order of the form")
    void decisionOrder() {
        ConsentRequest r = mapper.toRequest(form, session, valid());
        assertEquals(List.of(MUST, OPT), r.getModuleDecisions().stream().map(ModuleDecision::getModuleKey).toList());
    }
}
