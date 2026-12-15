package org.example.app.web;

import org.example.app.domain.StoredConsent;
import org.example.app.service.NotFoundException;
import org.example.app.service.SessionService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ConsentController {

    private final SessionService sessions;

    public ConsentController(SessionService sessions) { this.sessions = sessions; }

    @GetMapping("/consents/{id}")
    public Dtos.ConsentDto get(@PathVariable("id") String id) {
        StoredConsent c = sessions.getConsent(id);
        return new Dtos.ConsentDto(c.getId(), c.getSessionId(), c.getFormVersionId(), c.getStatus(), c.getMessages(),
                c.getTextHash(), c.getSignedAt(), c.getCreatedAt());
    }

    /** The FHIR Consent itself. */
    @GetMapping(value = "/consents/{id}/fhir", produces = "application/fhir+json")
    public ResponseEntity<String> fhir(@PathVariable("id") String id) {
        StoredConsent c = sessions.getConsent(id);
        if (c.getConsentJson() == null) {
            throw new NotFoundException("No FHIR Consent for " + id + " (status " + c.getStatus() + ")");
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/fhir+json")).body(c.getConsentJson());
    }
}
