package org.example.app.web;

import org.example.app.auth.AuditService;
import org.example.app.auth.CurrentUser;
import org.example.app.service.WithdrawalTemplateService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Administration of the gICS withdrawal templates (slots PARTIAL and FULL). Administrators only (see AccessRules). */
@RestController
@RequestMapping("/admin/gics-withdrawal-templates")
public class WithdrawalTemplateController {
    private final WithdrawalTemplateService templates;
    private final AuditService audit;

    public WithdrawalTemplateController(WithdrawalTemplateService templates, AuditService audit) {
        this.templates = templates;
        this.audit = audit;
    }

    @GetMapping
    public List<WithdrawalTemplateService.Info> list() { return templates.list(); }

    /**
     * The body is the exchange format file as exported from gICS. It is taken as text (not as a Jackson tree): Spring Boot 4 reads
     * JSON bodies with Jackson 3, and the template parser is the one that reports a file that is not valid JSON.
     */
    @PutMapping("/{slot}")
    public WithdrawalTemplateService.Info put(@PathVariable("slot") String slot, @RequestBody String file,
                                              @RequestParam(value = "placeholderReason", required = false) String placeholderReason) {
        WithdrawalTemplateService.Info info = templates.put(slot, file, placeholderReason, CurrentUser.name());
        if (info.placeholderConfirmation() != null) {
            audit.logCurrent("withdrawal.placeholders.confirmed", "withdrawal-template", info.slot(),
                    info.placeholderConfirmation().count() + " placeholder(s) accepted: " + info.placeholderConfirmation().reason());
        }
        return info;
    }

    @DeleteMapping("/{slot}")
    public ResponseEntity<Void> delete(@PathVariable("slot") String slot) {
        templates.delete(slot);
        return ResponseEntity.noContent().build();
    }
}
