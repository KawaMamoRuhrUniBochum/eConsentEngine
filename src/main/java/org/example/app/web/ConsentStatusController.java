package org.example.app.web;

import org.example.app.delivery.DeliveryException;
import org.example.app.delivery.DeliveryService;
import org.example.app.delivery.EffectiveState;
import org.example.app.delivery.ExistingConsent;
import org.example.app.delivery.TemplateModules;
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
    public record ModuleDto(String name, String state) { }
    /**
     * state: NONE, VALID, PARTLY_WITHDRAWN, WITHDRAWN or INVALID. modules: the effective answer per module of the chosen form
     * (ACCEPTED, WITHDRAWN, DECLINED, MIXED, NONE), empty when the target could not say. viaOtherForm: the policies are consented
     * to, but not by a consent of this form's template.
     */
    public record Response(boolean checked, String state, String target, String templateKey, String signedAt, String qualityType,
                           long accepted, long declined, long withdrawn, String message, java.util.List<ModuleDto> modules, boolean viaOtherForm) { }

    private final DeliveryService delivery;
    private final FormVersionService forms;

    public ConsentStatusController(DeliveryService delivery, FormVersionService forms) { this.delivery = delivery; this.forms = forms; }

    @PostMapping("/patients/consent-status")
    public Response status(@RequestBody Request body) {
        if (body == null || body.patientRef() == null || body.patientRef().isBlank()) throw new IllegalArgumentException("patientRef is required");
        if (body.formVersionId() == null || body.formVersionId().isBlank()) throw new IllegalArgumentException("formVersionId is required");
        org.example.app.domain.FormVersion form = forms.get(body.formVersionId());
        String templateKey = form.getTemplateKey();
        if (!delivery.enabled()) return unchecked(null, "Keine Zustellung konfiguriert, die Prüfung ist nicht möglich.");
        try {
            ExistingConsent e = delivery.existingConsent(body.patientRef(), templateKey);
            if (e == null) return unchecked(delivery.targetName(), "Das Zielsystem (" + delivery.targetName() + ") kann diese Prüfung nicht.");
            java.util.List<EffectiveState.Module> modules = java.util.List.of();
            try {
                java.util.Map<String, String> states = delivery.currentPolicyStates(body.patientRef(), templateKey);
                if (states != null) modules = EffectiveState.modules(TemplateModules.policiesByModule(form.getTemplateJson()), states);
            } catch (DeliveryException ex) {
                logger.warn("Policy states from {} not available, showing the consent only: {}", delivery.targetName(), ex.getMessage());
            }
            return answer(delivery.targetName(), e, modules);
        } catch (DeliveryException ex) {
            logger.warn("Pre-check against {} failed: {}", delivery.targetName(), ex.getMessage());
            return unchecked(delivery.targetName(), "Prüfung nicht möglich: " + ex.getMessage());
        }
    }

    public static Response answer(String target, ExistingConsent e, java.util.List<EffectiveState.Module> modules) {
        long a = modules.stream().filter(m -> EffectiveState.ACCEPTED.equals(m.state()) || EffectiveState.MIXED.equals(m.state())).count();
        long w = modules.stream().filter(m -> EffectiveState.WITHDRAWN.equals(m.state())).count();
        long d = modules.stream().filter(m -> EffectiveState.DECLINED.equals(m.state())).count();
        String state = e.state();
        boolean other = false;
        if (!modules.isEmpty()) {
            if (a > 0 && w > 0) state = "PARTLY_WITHDRAWN";
            else if (a > 0) { state = ExistingConsent.VALID; other = ExistingConsent.NONE.equals(e.state()); }
            else if (w > 0) state = "WITHDRAWN";
        }
        boolean fromModules = !modules.isEmpty() && (a > 0 || w > 0);
        return new Response(true, state, target, e.templateKey(), e.signedAt(), e.qualityType(),
                fromModules ? a : e.count("ACCEPTED"), fromModules ? d : e.count("DECLINED"), fromModules ? w : e.count("WITHDRAWN"), null,
                modules.stream().map(m -> new ModuleDto(m.name(), m.state())).toList(), other);
    }

    private static Response unchecked(String target, String message) { return new Response(false, null, target, null, null, null, 0, 0, 0, message, java.util.List.of(), false); }
}
