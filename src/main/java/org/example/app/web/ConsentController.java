package org.example.app.web;

import org.example.app.domain.ConsentSession;
import org.example.app.auth.AuthSettings;
import org.example.app.auth.CurrentUser;
import org.example.app.domain.Countersignature;
import org.example.app.domain.StoredConsent;
import org.example.app.domain.WorkflowState;
import org.example.app.domain.ConsentPdf;
import org.example.app.service.ConsentPdfService;
import org.example.app.service.ConsentService;
import org.example.app.service.ConsentService.ConsentView;
import org.example.app.service.NotFoundException;
import org.example.consent.submission.SignaturePayload;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Base64;
import java.util.List;

@RestController
public class ConsentController {

    private final ConsentService consents;
    private final ConsentPdfService pdfs;

    public ConsentController(ConsentService consents, ConsentPdfService pdfs) {
        this.consents = consents;
        this.pdfs = pdfs;
    }

    /** Newest first. state: AWAITING_COUNTERSIGNATURE, COMPLETE or NEEDS_ATTENTION. q: patient reference, name or id. */
    @GetMapping("/consents")
    public List<Dtos.ConsentSummaryDto> list(@RequestParam(name = "state", required = false) WorkflowState state,
                                             @RequestParam(name = "q", required = false) String q,
                                             @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return consents.list(state, q, limit).stream().map(ConsentController::summary).toList();
    }

    @GetMapping("/consents/{id}")
    public Dtos.ConsentDto get(@PathVariable("id") String id) {
        StoredConsent c = consents.get(id).consent();
        return new Dtos.ConsentDto(c.getId(), c.getSessionId(), c.getFormVersionId(), c.getStatus(), c.getMessages(),
                c.getTextHash(), c.getSignedAt(), c.getCreatedAt());
    }

    /** The signed text and both signatures, for the detail page and the printed copy. */
    @GetMapping("/consents/{id}/document")
    public Dtos.ConsentDocumentDto document(@PathVariable("id") String id) {
        ConsentView v = consents.get(id);
        StoredConsent c = v.consent();
        SignaturePayload ps = c.getSubmission() == null ? null : c.getSubmission().getSignature();
        Dtos.SignatureDto patient = ps == null ? null
                : new Dtos.SignatureDto(ps.getSignerName(), null, ps.getFormat(), ps.getImageBase64(), c.getSignedAt(), Dtos.DynamicsSummaryDto.of(ps.getDynamics()));
        Countersignature cs = c.getCountersignature();
        Dtos.SignatureDto counter = cs == null ? null
                : new Dtos.SignatureDto(cs.getSignerName(), cs.getFunction(), cs.getFormat(),
                        Base64.getEncoder().encodeToString(cs.getImageData()), cs.getSignedAt());
        String revocationHtml = v.session() != null && v.session().isRevocation()
                ? pdfs.revocationStatement(id).map(org.example.app.service.RevocationText.Statement::html).orElse(null) : null;
        SignaturePayload p2 = c.getSubmission() == null ? null : c.getSubmission().getSecondSignature();
        Dtos.SignatureDto second = p2 == null ? null
                : new Dtos.SignatureDto(p2.getSignerName(), null, p2.getFormat(), p2.getImageBase64(), c.getSignedAt(), Dtos.DynamicsSummaryDto.of(p2.getDynamics()));
        Integer guardians = v.session() == null ? null : v.session().getGuardianCount();
        return new Dtos.ConsentDocumentDto(summary(v), c.getMessages(), c.getTextHash(), c.getNarrativeHtml(), patient, counter, revocationHtml,
                second, guardians);
    }

    /** The informing person signs. 201 when stored, 200 when the same idempotency key was used before. */
    @PostMapping("/consents/{id}/countersignature")
    public ResponseEntity<Dtos.CountersignResultDto> countersign(@PathVariable("id") String id,
                                                                 @RequestBody Dtos.CountersignRequest b) {
        ConsentService.CountersignOutcome o = consents.countersign(id, new ConsentService.CountersignCommand(
                b.idempotencyKey(), signerName(b.signerName()), b.function(), b.format(), b.imageBase64(), b.signedAt()));
        var dto = new Dtos.CountersignResultDto(id, o.consent().getWorkflowState(), o.replay());
        return ResponseEntity.status(o.replay() ? HttpStatus.OK : HttpStatus.CREATED).body(dto);
    }

    /** With a login the signer is the signed-in person: the name sent by the browser is ignored. Without login (mode off) it is taken as sent. */
    private static String signerName(String sent) {
        CurrentUser.Principal p = CurrentUser.get();
        return p != null && !AuthSettings.OFF.equals(p.mode()) ? p.displayName() : sent;
    }

    /** Hash and seal status of the PDF. Creates the PDF on the first call; 409 while a signature is missing. */
    @GetMapping("/consents/{id}/pdf/info")
    public Dtos.PdfInfoDto pdfInfo(@PathVariable("id") String id) {
        consents.get(id); // 404 for an unknown consent
        ConsentPdf p = pdfs.ensure(id);
        return new Dtos.PdfInfoDto(p.getConsentId(), p.getSha256(), p.isSealed(), p.getSealDescription(), p.getCreatedAt(), p.getSize());
    }

    /** The PDF of a complete consent, the same bytes every time. */
    @GetMapping(value = "/consents/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> pdf(@PathVariable("id") String id) {
        consents.get(id);
        ConsentPdf p = pdfs.ensure(id);
        String name = "Einwilligung-" + id.substring(0, Math.min(8, id.length())) + ".pdf";
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .header("X-Document-SHA256", p.getSha256())
                .body(p.getBytes());
    }

    /** The FHIR Consent itself. */
    @GetMapping(value = "/consents/{id}/fhir", produces = {"application/fhir+json", "application/json"})
    public ResponseEntity<String> fhir(@PathVariable("id") String id) {
        StoredConsent c = consents.get(id).consent();
        if (c.getConsentJson() == null) {
            throw new NotFoundException("No FHIR Consent for " + id + " (status " + c.getStatus() + ")");
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/fhir+json")).body(c.getConsentJson());
    }

    private static Dtos.ConsentSummaryDto summary(ConsentView v) {
        StoredConsent c = v.consent();
        ConsentSession s = v.session();
        Countersignature cs = c.getCountersignature();
        return new Dtos.ConsentSummaryDto(c.getId(), c.getSessionId(),
                s == null ? null : s.getPatientRef(), s == null ? null : s.getPatientName(),
                s == null ? null : s.getInstitutionName(), v.templateKey(), c.getStatus(), c.getWorkflowState(),
                c.getSignedAt(), cs == null ? null : cs.getSignedAt(), cs == null ? null : cs.getSignerName(),
                v.revokesConsentId(), v.revocationSessionId(), v.revocationConsentId());
    }
}
