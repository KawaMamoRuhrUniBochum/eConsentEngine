package org.example.app.web;

import org.example.app.domain.ConsentSession;
import org.example.app.service.SessionService;
import org.example.consent.form.FormDefinition;
import org.example.consent.submission.TabletSubmission;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class SessionController {

    private final SessionService sessions;

    public SessionController(SessionService sessions) { this.sessions = sessions; }

    /** Staff start a session for a patient. The patient reference comes from staff, not from the tablet. */
    @PostMapping("/sessions")
    public ResponseEntity<Dtos.SessionDto> start(@RequestBody Dtos.StartSessionRequest body) {
        ConsentSession s = sessions.start(body.formVersionId(), body.patientRef(), body.organizationRef(),
                body.patientName(), body.institutionName(), birthDateOf(body.patientBirthDate()), body.guardianCount());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new Dtos.SessionDto(s.getId(), s.getFormVersionId(), s.getExpiresAt()));
    }

    private static java.time.LocalDate birthDateOf(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return java.time.LocalDate.parse(iso.trim()); }
        catch (java.time.format.DateTimeParseException e) { throw new IllegalArgumentException("patientBirthDate must be a date like 1980-02-29"); }
    }

    @GetMapping("/sessions/{id}/form")
    public Dtos.SessionFormDto form(@PathVariable("id") String id) {
        FormDefinition f = sessions.getForm(id);
        Dtos.RevocationDto rev = sessions.revocationInfo(sessions.getSession(id))
                .map(r -> new Dtos.RevocationDto(r.originalConsentId(), r.originalSignedAt(), r.acceptedModuleKeys())).orElse(null);
        // the name entered by staff (or found in the hospital system) is offered as the signer name, so the patient need not type it
        // (and with the birth date: the tablet asks "Are you X, born Y?" before the form)
        var session = sessions.getSession(id);
        String name = session.getPatientName();
        String birth = session.getPatientBirthDate() == null ? null : session.getPatientBirthDate().toString();
        return new Dtos.SessionFormDto(id, f.getTemplateKey(), f.getHeaderHtml(), f.getTitleHtml(), f.getBlocks(), rev,
                name == null || name.isBlank() ? null : name.trim(), birth,
                session.getGuardianCount() == null ? "PATIENT" : "GUARDIAN", session.getGuardianCount(), dynamicsConfig());
    }

    private Dtos.SignatureDynamicsConfigDto dynamicsConfig() {
        var p = sessions.dynamicsPolicy();
        if (!p.enabled()) return new Dtos.SignatureDynamicsConfigDto(false, p.source(), "", false, false, false, false, false, false);
        var c = p.capture();
        return new Dtos.SignatureDynamicsConfigDto(true, p.source(), p.notice(), c.pressure(), c.tilt(), c.twist(), c.contactSize(), c.deviceInfo(), c.coalesced());
    }

    /** 201 when stored, 200 when the same idempotency key was submitted before. */
    @PostMapping("/sessions/{id}/submission")
    public ResponseEntity<Dtos.SubmissionResultDto> submit(@PathVariable("id") String id,
                                                           @RequestBody TabletSubmission body) {
        SessionService.SubmissionOutcome o = sessions.submit(id, body);
        var dto = new Dtos.SubmissionResultDto(o.consent().getId(), o.consent().getStatus(), o.replay());
        return ResponseEntity.status(o.replay() ? HttpStatus.OK : HttpStatus.CREATED).body(dto);
    }

    /** Staff start the Widerruf of a complete consent; the patient then signs on the tablet with the returned session. */
    @PostMapping("/consents/{id}/revocation")
    public ResponseEntity<Dtos.SessionDto> startRevocation(@PathVariable("id") String id) {
        ConsentSession s = sessions.startRevocation(id);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Dtos.SessionDto(s.getId(), s.getFormVersionId(), s.getExpiresAt()));
    }

    /** Newest first, for the staff list of open and finished sessions. */
    @GetMapping("/sessions")
    public java.util.List<Dtos.SessionSummaryDto> list() {
        return sessions.listSessions().stream().map(s -> new Dtos.SessionSummaryDto(s.getId(), s.getPatientRef(),
                s.getPatientName(), sessions.templateKeyOf(s), s.getCreatedAt(), s.getExpiresAt(),
                sessions.stateOf(s).name(), sessions.consentIdOf(s).orElse(null), s.getRevokesConsentId())).toList();
    }

    @PostMapping("/sessions/{id}/cancel")
    public Dtos.SessionSummaryDto cancel(@PathVariable("id") String id) {
        ConsentSession s = sessions.cancel(id);
        return new Dtos.SessionSummaryDto(s.getId(), s.getPatientRef(), s.getPatientName(), sessions.templateKeyOf(s),
                s.getCreatedAt(), s.getExpiresAt(), sessions.stateOf(s).name(), sessions.consentIdOf(s).orElse(null), s.getRevokesConsentId());
    }
}
