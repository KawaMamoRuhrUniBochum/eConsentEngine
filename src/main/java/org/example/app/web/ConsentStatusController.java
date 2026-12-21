package org.example.app.web;

import org.example.app.delivery.DeliveryException;
import org.example.app.delivery.DeliveryService;
import org.example.app.delivery.ExistingConsent;
import org.example.app.service.FormVersionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pre-check for staff: does the delivery target already hold a consent of this patient for the chosen form?
 * Advice only, never a block: a new consent can be right (after a Widerruf, new form version). POST, because the patient
 * reference must not appear in an address or a proxy log. A target that is down gives checked=false, not an error.
 */
@RestController
public class ConsentStatusController {
    private static final Logger logger = LoggerFactory.getLogger(ConsentStatusController.class);

    public record Request(String patientRef, String formVersionId) { }
    /** checked=false: no answer (reason in message); state NONE / VALID / INVALID otherwise. */
    public record Response(boolean checked, String state, String target, String templateKey, String signedAt, String qualityType,
                           long accepted, long declined, long withdrawn, String message) { }

    private final DeliveryService delivery;
    private final FormVersionService forms;

    public ConsentStatusController(DeliveryService delivery, FormVersionService forms) { this.delivery = delivery; this.forms = forms; }

    @PostMapping("/patients/consent-status")
    public Response status(@RequestBody Request body) {
        if (body == null || body.patientRef() == null || body.patientRef().isBlank()) throw new IllegalArgumentException("patientRef is required");
        if (body.formVersionId() == null || body.formVersionId().isBlank()) throw new IllegalArgumentException("formVersionId is required");
        String templateKey = forms.get(body.formVersionId()).getTemplateKey();
        if (!delivery.enabled()) return unchecked(null, "Keine Zustellung konfiguriert, die Prüfung ist nicht möglich.");
        try {
            ExistingConsent e = delivery.existingConsent(body.patientRef(), templateKey);
            if (e == null) return unchecked(delivery.targetName(), "Das Zielsystem (" + delivery.targetName() + ") kann diese Prüfung nicht.");
            return new Response(true, e.state(), delivery.targetName(), e.templateKey(), e.signedAt(), e.qualityType(),
                    e.count("ACCEPTED"), e.count("DECLINED"), e.count("WITHDRAWN"), null);
        } catch (DeliveryException ex) {
            logger.warn("Pre-check against {} failed: {}", delivery.targetName(), ex.getMessage());
            return unchecked(delivery.targetName(), "Prüfung nicht möglich: " + ex.getMessage());
        }
    }

    private static Response unchecked(String target, String message) { return new Response(false, null, target, null, null, null, 0, 0, 0, message); }
}
