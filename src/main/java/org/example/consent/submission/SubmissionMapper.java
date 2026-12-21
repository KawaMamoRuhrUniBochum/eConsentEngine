package org.example.consent.submission;

import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.populator.ModuleDecision;
import org.example.consent.populator.SignatureData;
import org.example.consent.submission.SubmissionProblem.Code;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Checks what the tablet sent against the form it was shown and turns it into a
 * ConsentRequest for the existing ConsentPopulator.
 *
 * Rules:
 *  - every question has an answer (no answer is not the same as NO);
 *  - no answer for an unknown module or for an info block;
 *  - a mandatory question must be answered YES;
 *  - a signature with a name, a format and a decodable, non-empty image;
 *  - a signing time that is not in the future.
 * All problems are collected and reported together.
 */
public class SubmissionMapper {

    /** Allowed difference between the tablet clock and the server clock. */
    static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

    private final Clock clock;

    public SubmissionMapper() { this(Clock.systemUTC()); }

    public SubmissionMapper(Clock clock) { this.clock = clock; }

    public ConsentRequest toRequest(FormDefinition form, SessionContext session, TabletSubmission submission) {
        return toRequest(form, session, submission, false);
    }

    /**
     * @param revocation true for a Widerruf: a mandatory question may then be answered NO (withdrawing the consent
     *                   withdraws the mandatory parts too). Everything else is checked as for a consent.
     */
    public ConsentRequest toRequest(FormDefinition form, SessionContext session, TabletSubmission submission, boolean revocation) {
        List<SubmissionProblem> problems = new ArrayList<>();

        if (session == null || isBlank(session.getPatientId()))
            problems.add(new SubmissionProblem(Code.PATIENT_MISSING, null, "The session has no patient reference"));
        if (session == null || isBlank(session.getOrganizationId()))
            problems.add(new SubmissionProblem(Code.ORGANIZATION_MISSING, null, "The session has no organization reference"));

        Map<String, Answer> answers = submission.getAnswers();

        for (String key : answers.keySet()) {
            FormBlock block = form.findBlock(key).orElse(null);
            if (block == null) {
                problems.add(new SubmissionProblem(Code.UNKNOWN_QUESTION, key, "The form has no module with this key"));
            } else if (!block.isQuestion()) {
                problems.add(new SubmissionProblem(Code.ANSWER_FOR_INFO_BLOCK, key, "This block is text only and cannot be answered"));
            }
        }

        for (FormBlock q : form.questions()) {
            Answer a = answers.get(q.getModuleKey());
            if (a == null) {
                problems.add(new SubmissionProblem(Code.MISSING_ANSWER, q.getModuleKey(), "No answer for " + q.getModuleName()));
            } else if (!revocation && q.isMandatory() && a == Answer.NO) {
                problems.add(new SubmissionProblem(Code.MANDATORY_DECLINED, q.getModuleKey(),
                        q.getModuleName() + " is mandatory and was declined"));
            }
        }

        byte[] image = checkSignature(submission.getSignature(), problems);
        boolean two = session != null && Integer.valueOf(2).equals(session.getGuardianCount());
        if (two) {
            checkSignature(submission.getSecondSignature(), problems, true);
            SignaturePayload a = submission.getSignature(), b = submission.getSecondSignature();
            if (a != null && b != null && !isBlank(a.getSignerName()) && !isBlank(b.getSignerName())
                    && a.getSignerName().trim().equalsIgnoreCase(b.getSignerName().trim()))
                problems.add(new SubmissionProblem(Code.SIGNERS_NOT_DIFFERENT, null, "Both legal representatives have the same name"));
        } else if (submission.getSecondSignature() != null) {
            problems.add(new SubmissionProblem(Code.SECOND_SIGNATURE_NOT_EXPECTED, null, "This session expects only one signature"));
        }
        checkSignedAt(submission.getSignedAt(), problems);

        if (!problems.isEmpty()) throw new SubmissionRejectedException(problems);

        ConsentRequest request = new ConsentRequest();
        request.setTemplateKey(form.getTemplateKey());
        request.setPatientId(session.getPatientId());
        request.setOrganizationId(session.getOrganizationId());
        if (session.getPatientName() != null) request.setPatientName(session.getPatientName());
        if (session.getOrganizationName() != null) request.setOrganizationName(session.getOrganizationName());
        if (session.getInstitutionName() != null) request.setInstitutionName(session.getInstitutionName());
        if (session.getSourceReference() != null) request.setSourceReference(session.getSourceReference());
        request.setConsentDate(Date.from(submission.getSignedAt()));

        for (FormBlock q : form.questions()) {
            ModuleDecision d = new ModuleDecision();
            d.setModuleKey(q.getModuleKey());
            d.setModuleName(q.getModuleName());
            d.setStatus(answers.get(q.getModuleKey()) == Answer.YES ? "ACCEPTED" : "DECLINED");
            request.addModuleDecision(d);
        }

        SignaturePayload sp = submission.getSignature();
        SignatureData sd = new SignatureData();
        sd.setImageData(image);
        sd.setFormat(sp.getFormat());
        sd.setSignerName(sp.getSignerName());
        sd.setSignedDate(Date.from(submission.getSignedAt()));
        request.setSignature(sd);

        return request;
    }

    private byte[] checkSignature(SignaturePayload sp, List<SubmissionProblem> problems) { return checkSignature(sp, problems, false); }

    private byte[] checkSignature(SignaturePayload sp, List<SubmissionProblem> problems, boolean second) {
        if (sp == null) {
            problems.add(second ? new SubmissionProblem(Code.SECOND_SIGNATURE_MISSING, null, "The second legal representative has not signed")
                    : new SubmissionProblem(Code.SIGNATURE_MISSING, null, "No signature"));
            return null;
        }
        if (isBlank(sp.getSignerName()))
            problems.add(new SubmissionProblem(Code.SIGNER_NAME_MISSING, null, "The signer name is empty"));
        if (isBlank(sp.getFormat()))
            problems.add(new SubmissionProblem(Code.SIGNATURE_FORMAT_MISSING, null, "The signature format is empty"));
        if (isBlank(sp.getImageBase64())) {
            problems.add(new SubmissionProblem(Code.SIGNATURE_IMAGE_INVALID, null, "The signature image is empty"));
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(sp.getImageBase64().trim());
            if (bytes.length == 0)
                problems.add(new SubmissionProblem(Code.SIGNATURE_IMAGE_INVALID, null, "The signature image is empty"));
            return bytes;
        } catch (IllegalArgumentException e) {
            problems.add(new SubmissionProblem(Code.SIGNATURE_IMAGE_INVALID, null, "The signature image is not valid Base64"));
            return null;
        }
    }

    private void checkSignedAt(Instant signedAt, List<SubmissionProblem> problems) {
        if (signedAt == null) {
            problems.add(new SubmissionProblem(Code.SIGNED_AT_MISSING, null, "No signing time"));
        } else if (signedAt.isAfter(clock.instant().plus(CLOCK_SKEW))) {
            problems.add(new SubmissionProblem(Code.SIGNED_AT_IN_FUTURE, null, "The signing time is in the future"));
        }
    }

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
}
