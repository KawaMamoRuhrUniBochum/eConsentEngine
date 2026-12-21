package org.example.app.web;

import org.example.app.service.WithdrawalTemplateService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Administration of the gICS withdrawal templates (slots PARTIAL and FULL). Administrators only (see AccessRules). */
@RestController
@RequestMapping("/admin/gics-withdrawal-templates")
public class WithdrawalTemplateController {
    private final WithdrawalTemplateService templates;

    public WithdrawalTemplateController(WithdrawalTemplateService templates) { this.templates = templates; }

    @GetMapping
    public List<WithdrawalTemplateService.Info> list() { return templates.list(); }

    /**
     * The body is the exchange format file as exported from gICS. It is taken as text (not as a Jackson tree): Spring Boot 4 reads
     * JSON bodies with Jackson 3, and the template parser is the one that reports a file that is not valid JSON.
     */
    @PutMapping("/{slot}")
    public WithdrawalTemplateService.Info put(@PathVariable("slot") String slot, @RequestBody String file) {
        return templates.put(slot, file);
    }

    @DeleteMapping("/{slot}")
    public ResponseEntity<Void> delete(@PathVariable("slot") String slot) {
        templates.delete(slot);
        return ResponseEntity.noContent().build();
    }
}
