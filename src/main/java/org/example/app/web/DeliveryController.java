package org.example.app.web;

import org.example.app.delivery.DeliveryException;
import org.example.app.delivery.DeliveryRecord;
import org.example.app.delivery.DeliveryService;
import org.springframework.web.bind.annotation.*;

/** Admin view of the delivery queue. No login yet, like the rest of the admin API. */
@RestController
@RequestMapping("/admin/delivery")
public class DeliveryController {

    private final DeliveryService delivery;
    private final int maxAttempts;

    public DeliveryController(DeliveryService delivery, org.example.app.delivery.DeliveryConfig config) {
        this.delivery = delivery;
        this.maxAttempts = config.maxAttempts();
    }

    @GetMapping
    public Dtos.DeliveryOverviewDto overview() {
        DeliveryService.Counts c = delivery.counts();
        return new Dtos.DeliveryOverviewDto(delivery.enabled(), delivery.targetName(), delivery.describe(),
                c.pending(), c.sent(), c.failed(), maxAttempts, delivery.list().stream().map(DeliveryController::dto).toList());
    }

    /** Puts a failed delivery back in the queue. */
    @PostMapping("/{consentId}/retry")
    public Dtos.DeliveryRecordDto retry(@PathVariable("consentId") String consentId) {
        return dto(delivery.retry(consentId));
    }

    /** Asks the target server whether it answers. Always 200: the answer says whether it worked. */
    @PostMapping("/test")
    public Dtos.DeliveryTestDto test() {
        try {
            return new Dtos.DeliveryTestDto(true, delivery.testConnection());
        } catch (DeliveryException e) {
            return new Dtos.DeliveryTestDto(false, e.getMessage());
        }
    }

    private static Dtos.DeliveryRecordDto dto(DeliveryService.View v) {
        DeliveryRecord r = v.record();
        return new Dtos.DeliveryRecordDto(r.getConsentId(), v.patientRef(), v.patientName(), v.templateKey(), r.getStatus().name(),
                r.getAttempts(), r.getLastError(), r.getLastAttemptAt(), r.getNextAttemptAt(), r.getSentAt(), r.getRemoteRef());
    }
}
