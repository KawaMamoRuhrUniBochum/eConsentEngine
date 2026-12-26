package org.example.app.web;

import org.example.app.auth.AuditService;
import org.example.app.auth.CurrentUser;
import org.example.app.domain.FormVersion;
import org.example.app.domain.PolicyValidity;
import org.example.app.service.FormUploadService;
import org.example.app.service.FormVersionService;
import org.example.app.service.PolicyCatalogService;
import org.example.app.service.UploadResult;
import org.example.app.store.PolicyCatalogStore;
import org.example.consent.form.FormDefinition;
import org.example.consent.model.PolicyPeriod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * Administration: form versions (draft, validity, activation) and the catalog of validity periods per policy.
 * Role ADMIN, checked by the login filter.
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final FormVersionService versions;
    private final FormUploadService uploads;
    private final PolicyCatalogService catalog;
    private final AuditService audit;

    public AdminController(FormVersionService versions, FormUploadService uploads, PolicyCatalogService catalog, AuditService audit) {
        this.versions = versions;
        this.uploads = uploads;
        this.catalog = catalog;
        this.audit = audit;
    }

    // ---- form versions ----

    /** All versions, newest first: drafts, active and retired. */
    @GetMapping("/form-versions")
    public List<Dtos.AdminFormVersionDto> list() {
        return versions.listAll().stream().map(this::dto).toList();
    }

    @GetMapping("/form-versions/{id}")
    public Dtos.AdminFormVersionDto get(@PathVariable("id") String id) { return dto(versions.get(id)); }

    /**
     * Step 1: upload template and profile as a draft. The answer lists every policy of the template and whether
     * its validity period is known (from the catalog) or missing.
     */
    @PostMapping(value = "/form-drafts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Dtos.AdminDraftDto> createDraft(@RequestParam("template") MultipartFile template,
                                                          @RequestParam("profile") MultipartFile profile,
                                                          @RequestParam(value = "templateKey", required = false) String templateKey,
                                                          @RequestParam(value = "minAgeYears", required = false) Integer minAgeYears,
                                                          @RequestParam(value = "maxAgeYears", required = false) Integer maxAgeYears,
                                                          @RequestParam(value = "signerRole", required = false) String signerRole) throws IOException {
        FormVersion.checkAgeRange(minAgeYears, maxAgeYears); // before anything is stored
        org.example.app.domain.SignerRole role = org.example.app.domain.SignerRole.of(signerRole);
        FormUploadService.DraftResult r = uploads.createDraft(template.getBytes(), profile.getBytes(), templateKey);
        if (minAgeYears != null || maxAgeYears != null) versions.setAgeRange(r.version().getId(), minAgeYears, maxAgeYears);
        if (role != org.example.app.domain.SignerRole.PATIENT) versions.setSignerRole(r.version().getId(), role);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Dtos.AdminDraftDto(dto(r.version()), r.warnings()));
    }

    /** A new draft with the same files and validity, to change the validity of an existing version. */
    @PostMapping("/form-versions/{id}/copy")
    public ResponseEntity<Dtos.AdminDraftDto> copy(@PathVariable("id") String id) {
        FormUploadService.DraftResult r = uploads.copyToDraft(id);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Dtos.AdminDraftDto(dto(r.version()), r.warnings()));
    }

    /** Step 2: enter validity periods (drafts only). */
    @PutMapping("/form-versions/{id}/validity")
    public Dtos.AdminFormVersionDto setValidity(@PathVariable("id") String id, @RequestBody Dtos.SetValidityRequest body) {
        List<PolicyValidity> entries = (body.rules() == null ? List.<Dtos.ValidityEntryRequest>of() : body.rules()).stream()
                .map(r -> new PolicyValidity(r.code(), r.display(), r.durationYears(), r.inclusiveEndDay(), List.of(), null)).toList();
        return dto(uploads.setValidity(id, entries));
    }

    /** Step 3: check with the engine and activate. 422 with the problems (draft stays a draft) when something is missing or invalid. */
    /** The age range the form is meant for (advice for staff). Allowed in every status; both limits may be null. */
    /** Sets who signs the form: PATIENT or GUARDIAN (legal representatives of a minor). Allowed in every status. */
    @PutMapping("/form-versions/{id}/signer-role")
    public Dtos.AdminFormVersionDto setSignerRole(@PathVariable("id") String id, @RequestBody Dtos.SignerRoleRequest body) {
        return dto(versions.setSignerRole(id, org.example.app.domain.SignerRole.of(body.signerRole())));
    }

    @PutMapping("/form-versions/{id}/age-range")
    public Dtos.AdminFormVersionDto setAgeRange(@PathVariable("id") String id, @RequestBody Dtos.AgeRangeRequest body) {
        return dto(versions.setAgeRange(id, body.minAgeYears(), body.maxAgeYears()));
    }

    @PostMapping("/form-versions/{id}/activate")
    public Dtos.AdminActivationDto activate(@PathVariable("id") String id, @RequestBody(required = false) Dtos.ActivateRequest body) {
        boolean retireOthers = body != null && Boolean.TRUE.equals(body.retireOthers());
        boolean remember = body == null || body.rememberInCatalog() == null || body.rememberInCatalog();
        UploadResult r = uploads.activate(id, retireOthers, remember, body == null ? null : body.placeholderReason(), CurrentUser.name());
        if (r.version().getPlaceholderConfirmation() != null) {
            audit.logCurrent("form.placeholders.confirmed", "form", id, r.version().getPlaceholderConfirmation().count()
                    + " placeholder(s) accepted: " + r.version().getPlaceholderConfirmation().reason());
        }
        return new Dtos.AdminActivationDto(dto(r.version()), r.blocks(), r.questions(), r.dryRuns(), r.warnings());
    }

    @DeleteMapping("/form-versions/{id}")
    public ResponseEntity<Void> deleteDraft(@PathVariable("id") String id) {
        versions.deleteDraft(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/form-versions/{id}/retire")
    public Dtos.AdminFormVersionDto retire(@PathVariable("id") String id) { return dto(versions.retire(id)); }

    @PostMapping("/form-versions/{id}/reactivate")
    public Dtos.AdminFormVersionDto reactivate(@PathVariable("id") String id) { return dto(versions.reactivate(id)); }

    /** The form as a tablet would show it. */
    @GetMapping("/form-versions/{id}/preview")
    public Dtos.SessionFormDto preview(@PathVariable("id") String id) {
        FormDefinition f = uploads.preview(id);
        return new Dtos.SessionFormDto("preview", f.getTemplateKey(), f.getHeaderHtml(), f.getTitleHtml(), f.getBlocks());
    }

    // ---- catalog ----

    @GetMapping("/policy-validity")
    public List<Dtos.CatalogEntryDto> catalog() { return catalog.list().stream().map(AdminController::dto).toList(); }

    /** Adds or replaces one default. Does not change existing form versions or consents. */
    @PutMapping("/policy-validity")
    public Dtos.CatalogEntryDto put(@RequestBody Dtos.ValidityEntryRequest body) {
        return dto(catalog.put(body.code(), body.display(), body.durationYears(), body.inclusiveEndDay()));
    }

    @DeleteMapping("/policy-validity")
    public ResponseEntity<Void> delete(@RequestParam("code") String code) {
        catalog.delete(code);
        return ResponseEntity.noContent().build();
    }

    /** The catalog in the format of policy-validity-rules.json. */
    @GetMapping("/policy-validity/export")
    public ResponseEntity<List<Dtos.ValidityEntryRequest>> export() {
        List<Dtos.ValidityEntryRequest> rules = catalog.list().stream().map(e -> new Dtos.ValidityEntryRequest(
                e.validity().code(), e.validity().display(), e.validity().durationYears(), e.validity().inclusiveEndDay())).toList();
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"policy-validity-rules.json\"")
                .body(rules);
    }

    /** Imports a rules file (same format as the export). All or nothing. */
    @PostMapping("/policy-validity/import")
    public Dtos.ImportResultDto importRules(@RequestBody Dtos.ImportRulesRequest body) {
        List<PolicyPeriod> rules = (body.rules() == null ? List.<Dtos.ValidityEntryRequest>of() : body.rules()).stream().map(r -> {
            PolicyPeriod p = new PolicyPeriod();
            p.setCode(r.code());
            p.setDisplay(r.display());
            p.setDurationYears(r.durationYears());
            p.setInclusiveEndDay(r.inclusiveEndDay());
            return p;
        }).toList();
        int n = catalog.importRules(rules, Boolean.TRUE.equals(body.replace()));
        return new Dtos.ImportResultDto(n, catalog.list().stream().map(AdminController::dto).toList());
    }

    // ---- mapping ----

    private Dtos.AdminFormVersionDto dto(FormVersion v) {
        List<Dtos.PolicyValidityDto> policies = v.getValidity().stream().map(p -> new Dtos.PolicyValidityDto(
                p.code(), p.display(), p.durationYears(), p.inclusiveEndDay(), p.modules(), p.source())).toList();
        int missing = v.missingValidity().size();
        return new Dtos.AdminFormVersionDto(v.getId(), v.getTemplateKey(), v.getStatus(), v.getCreatedAt(), v.getActivatedAt(),
                v.getCreatedFrom(), v.getTemplateSha256(), v.getProfileSha256(), policies, missing,
                v.isDraft() && missing == 0 && !policies.isEmpty(), policies.isEmpty() && !v.isDraft(),
                v.getMinAgeYears(), v.getMaxAgeYears(), v.getSignerRole().name(),
                v.isDraft() ? uploads.placeholders(v).stream().map(f -> new Dtos.PlaceholderDto(f.kind(), f.where(), f.text())).toList() : List.of(),
                v.getPlaceholderConfirmation() == null ? null : new Dtos.PlaceholderConfirmationDto(v.getPlaceholderConfirmation().reason(),
                        v.getPlaceholderConfirmation().by(), v.getPlaceholderConfirmation().at(), v.getPlaceholderConfirmation().count()));
    }

    private static Dtos.CatalogEntryDto dto(PolicyCatalogStore.Entry e) {
        PolicyValidity v = e.validity();
        return new Dtos.CatalogEntryDto(v.code(), v.display(), v.durationYears(), v.inclusiveEndDay(), e.updatedAt());
    }
}
