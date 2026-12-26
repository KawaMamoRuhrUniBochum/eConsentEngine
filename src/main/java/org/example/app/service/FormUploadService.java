package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.domain.PolicyValidity;
import org.example.app.store.InMemoryPolicyCatalogStore;
import org.example.consent.populator.PolicyPeriodLoader;
import org.example.consent.populator.PolicyPeriodRegistry;
import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.loader.ConsentTemplateLoader;
import org.example.consent.model.ConsentTemplate;
import org.example.consent.model.ExchangeFormatDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SessionContext;
import org.example.consent.submission.SignaturePayload;
import org.example.consent.submission.SubmissionMapper;
import org.example.consent.submission.SubmissionRejectedException;
import org.example.consent.submission.TabletSubmission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * Phase A of the guideline: an admin uploads a template and a profile. Before the version can be used,
 * the engine builds Consents from generated answers and validates them with the uploaded profile.
 * Only a version that passes becomes ACTIVE. A version that fails is not stored.
 *
 * Two dry runs, so that both kinds of provision are built and validated:
 * all questions answered YES, and only the mandatory questions YES (everything else NO).
 */
public class FormUploadService {

    private static final Logger logger = LoggerFactory.getLogger(FormUploadService.class);
    static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    /** Reads the template keys ("domain;name;version") from an exchange format file. Replaceable in tests. */
    @FunctionalInterface
    public interface TemplateInspector {
        List<String> templateKeys(String templateJson) throws Exception;
    }

    /** Finds the policies of one template inside an exchange format file. Replaceable in tests. */
    @FunctionalInterface
    public interface PolicyInspector {
        List<TemplatePolicyScanner.TemplatePolicy> policies(String templateJson, String templateKey) throws Exception;
    }

    /** A new draft and the things the admin should know about it. */
    public record DraftResult(FormVersion version, List<String> warnings) { }

    private final FormVersionService formVersions;
    private final FormRuntime runtime;
    private final Clock clock;
    private final TemplateInspector inspector;
    private final PolicyInspector policyInspector;
    private final PolicyCatalogService catalog;

    /** For tests and the library use: the catalog is filled with the bundled policy-validity-rules.json. */
    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock) {
        this(formVersions, runtime, clock, FormUploadService::keysFromExchangeFormat,
                FormUploadService::policiesFromExchangeFormat, defaultCatalog(clock));
    }

    /** For tests with a fake engine: the template has no policies, so no validity is needed. */
    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock,
                             TemplateInspector inspector) {
        this(formVersions, runtime, clock, inspector, (json, key) -> List.of(),
                new PolicyCatalogService(new InMemoryPolicyCatalogStore(), clock));
    }

    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock,
                             PolicyCatalogService catalog) {
        this(formVersions, runtime, clock, FormUploadService::keysFromExchangeFormat,
                FormUploadService::policiesFromExchangeFormat, catalog);
    }

    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock,
                             TemplateInspector inspector, PolicyInspector policyInspector, PolicyCatalogService catalog) {
        this.formVersions = formVersions;
        this.runtime = runtime;
        this.clock = clock;
        this.inspector = inspector;
        this.policyInspector = policyInspector;
        this.catalog = catalog;
    }

    private static PolicyCatalogService defaultCatalog(Clock clock) {
        PolicyCatalogService c = new PolicyCatalogService(new InMemoryPolicyCatalogStore(), clock);
        c.seedIfEmpty(PolicyPeriodLoader.loadDefault());
        return c;
    }

    // ---- one step: upload and activate (needs a catalog entry for every policy) ----

    /**
     * Upload and activate in one step. Every policy of the template needs a validity period in the catalog,
     * otherwise the upload is refused and the problems say which policies are missing (use a draft then).
     *
     * @param templateKey "domain;name;version". May be null when the file holds exactly one template.
     * @throws FormCheckFailedException with every problem found (nothing is stored)
     */
    public UploadResult upload(byte[] templateBytes, byte[] profileBytes, String templateKey) {
        return upload(templateBytes, profileBytes, templateKey, null, null);
    }

    /**
     * Same, with a reason for leftover placeholders in the template text (at least 10 characters). It is meant for the bundled
     * templates that are registered at start, whose text is published as it is; the reason and the actor are stored with the
     * version like at the activation of a draft. The REST upload passes none and is refused when the scanner finds anything.
     */
    public UploadResult upload(byte[] templateBytes, byte[] profileBytes, String templateKey, String placeholderReason, String actor) {
        List<CheckProblem> problems = new ArrayList<>();
        String templateJson = decode("template", templateBytes, problems);
        String profileJson = decode("profile", profileBytes, problems);
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);

        String key = chooseTemplate(templateJson, templateKey, problems);
        if (key == null) throw new FormCheckFailedException(problems);

        List<PolicyValidity> rows = rowsFor(templateJson, key, problems);
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);
        for (PolicyValidity r : rows) {
            if (!r.isComplete()) {
                problems.add(new CheckProblem("validity", "No validity period for policy " + r.code() + " (" + nz(r.display())
                        + "). Upload the files as a draft and enter the validity before activating."));
            }
        }
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);
        List<PlaceholderScanner.Finding> leftovers = PlaceholderScanner.scan(templateJson, key);

        String id = formVersions.newId();
        FormVersion candidate = new FormVersion(id, key, templateJson, profileJson, FormVersionStatus.ACTIVE, clock.instant());
        candidate.setValidity(rows);
        CheckOutcome outcome = check(candidate); // the engine problems come first, then the placeholders
        if (!leftovers.isEmpty()) {
            if (placeholderReason == null) { // no way to confirm in one step: the draft flow asks for the reason
                problems.add(new CheckProblem("placeholders", leftovers.size() + " leftover placeholder(s) in the template (for example "
                        + leftovers.get(0).text() + "). Fix the text in gICS, or upload the files as a draft and activate it with a reason."));
                throw new FormCheckFailedException(problems);
            }
            PlaceholderScanner.require(leftovers, "the template", placeholderReason);
        }
        FormVersion stored = formVersions.register(id, key, templateJson, profileJson, rows);
        if (!leftovers.isEmpty()) {
            stored.setPlaceholderConfirmation(new org.example.app.domain.PlaceholderConfirmation(placeholderReason.trim(),
                    actor == null || actor.isBlank() ? "unknown" : actor, clock.instant(), leftovers.size()));
            formVersions.update(stored);
        }
        logger.info("Form version {} accepted: {} (template {}, profile {})", id, key,
                stored.getTemplateSha256(), stored.getProfileSha256());
        return new UploadResult(stored, outcome.form.getBlocks().size(), outcome.form.questions().size(),
                outcome.dryRuns, outcome.warnings);
    }

    // ---- two steps: draft, validity, activate ----

    /**
     * Stores the files as a DRAFT. The policies of the template are listed with their validity from the catalog;
     * a policy that is not in the catalog has no validity (MISSING) and must be completed before activation.
     * Only the files are checked for being readable here, the full check runs at activation.
     */
    public DraftResult createDraft(byte[] templateBytes, byte[] profileBytes, String templateKey) {
        List<CheckProblem> problems = new ArrayList<>();
        String templateJson = decode("template", templateBytes, problems);
        String profileJson = decode("profile", profileBytes, problems);
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);
        String key = chooseTemplate(templateJson, templateKey, problems);
        if (key == null) throw new FormCheckFailedException(problems);
        List<PolicyValidity> rows = rowsFor(templateJson, key, problems);
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);

        FormVersion draft = formVersions.createDraft(formVersions.newId(), key, templateJson, profileJson, rows, null);
        List<String> warnings = new ArrayList<>();
        for (FormVersion other : formVersions.listAll()) {
            if (!other.getId().equals(draft.getId()) && !other.isDraft() && other.getTemplateKey().equals(key)
                    && other.getTemplateSha256().equals(draft.getTemplateSha256())
                    && other.getProfileSha256().equals(draft.getProfileSha256())) {
                warnings.add("The same template and profile are already in version " + other.getId() + " (" + other.getStatus() + ")");
            }
        }
        if (rows.isEmpty()) warnings.add("The template uses no policies with a FHIR policy code");
        int leftovers = PlaceholderScanner.scan(templateJson, key).size();
        if (leftovers > 0) warnings.add(leftovers + " leftover placeholder(s) in the template text (see the version page). Activation needs a reason, or fix the text in gICS and upload a new version.");
        logger.info("Draft {} created: {} ({} policies, {} without validity)", draft.getId(), key, rows.size(),
                draft.missingValidity().size());
        return new DraftResult(draft, warnings);
    }

    /** A new draft with the files and validity of an existing version, to change the validity (versions never change). */
    public DraftResult copyToDraft(String sourceId) {
        FormVersion src = formVersions.get(sourceId);
        List<CheckProblem> problems = new ArrayList<>();
        List<PolicyValidity> rows = src.getValidity();
        if (rows.isEmpty()) {
            rows = rowsFor(src.getTemplateJson(), src.getTemplateKey(), problems);
            if (!problems.isEmpty()) throw new FormCheckFailedException(problems);
        } else {
            rows = rows.stream().map(r -> r.withValues(r.durationYears(), r.inclusiveEndDay(), null, PolicyValidity.ENTERED)).toList();
        }
        FormVersion draft = formVersions.createDraft(formVersions.newId(), src.getTemplateKey(), src.getTemplateJson(),
                src.getProfileJson(), rows, src.getId());
        if (src.getMinAgeYears() != null || src.getMaxAgeYears() != null) {
            draft.setAgeRange(src.getMinAgeYears(), src.getMaxAgeYears()); // the age range is copied too
            formVersions.update(draft);
        }
        if (src.isGuardianForm()) {
            draft.setSignerRole(src.getSignerRole()); // who signs is copied too
            formVersions.update(draft);
        }
        return new DraftResult(draft, List.of());
    }

    /**
     * Sets validity values on a draft. Entries are matched by policy code; a code the template does not use is
     * refused. Entries with both values null reset the policy to MISSING. Nothing is changed when any entry is invalid.
     */
    public FormVersion setValidity(String draftId, List<PolicyValidity> entries) {
        FormVersion v = formVersions.get(draftId);
        if (!v.isDraft()) throw new ConflictException("The validity of a " + v.getStatus() + " version cannot be changed. Create a new draft from it.");
        java.util.Map<String, PolicyValidity> byCode = new java.util.LinkedHashMap<>();
        v.getValidity().forEach(r -> byCode.put(PolicyPeriodRegistry.normalize(r.code()), r));

        List<String> bad = new ArrayList<>();
        for (PolicyValidity e : entries == null ? List.<PolicyValidity>of() : entries) {
            String code = PolicyPeriodRegistry.normalize(e.code());
            PolicyValidity current = code == null ? null : byCode.get(code);
            if (current == null) { bad.add("policy " + e.code() + " is not used by this template"); continue; }
            if (e.durationYears() == null && e.inclusiveEndDay() == null) {
                byCode.put(code, current.withValues(null, null, null, PolicyValidity.MISSING));
                continue;
            }
            String problem = e.problem();
            if (problem != null) { bad.add(code + ": " + problem); continue; }
            byCode.put(code, current.withValues(e.durationYears(), e.inclusiveEndDay(), null, PolicyValidity.ENTERED));
        }
        if (!bad.isEmpty()) throw new IllegalArgumentException(String.join("; ", bad));
        v.setValidity(new ArrayList<>(byCode.values()));
        formVersions.update(v);
        runtime.discard(draftId); // an engine built earlier used the old values
        return v;
    }

    /**
     * Activates a draft: every policy needs a valid period, then the engine builds and validates test Consents
     * with exactly these periods. On any problem the draft stays a draft.
     *
     * @param retireOthers also retires the other ACTIVE versions of the same template
     * @param remember     adds periods that were entered here to the catalog (only for codes the catalog does not have)
     */
    public UploadResult activate(String draftId, boolean retireOthers, boolean remember) {
        return activate(draftId, retireOthers, remember, null, null);
    }

    /**
     * Same, with the confirmation for leftover placeholders in the template text: without a reason (at least 10 characters) the
     * activation is refused while the scanner finds any. The reason, the person and the time are kept with the version.
     */
    public UploadResult activate(String draftId, boolean retireOthers, boolean remember, String placeholderReason, String actor) {
        FormVersion v = formVersions.get(draftId);
        if (!v.isDraft()) throw new ConflictException("Only a draft can be activated (state " + v.getStatus() + ")");
        List<PlaceholderScanner.Finding> leftovers = PlaceholderScanner.scan(v.getTemplateJson(), v.getTemplateKey());
        PlaceholderScanner.require(leftovers, "the template", placeholderReason);

        List<CheckProblem> problems = new ArrayList<>();
        for (PolicyValidity r : v.getValidity()) {
            String p = r.problem();
            if (p != null) {
                problems.add(new CheckProblem("validity", (r.isComplete() ? "" : "No validity period for ") + "policy " + r.code()
                        + (nz(r.display()).isEmpty() ? "" : " (" + r.display() + ")") + (r.isComplete() ? ": " + p : "")));
            }
        }
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);

        runtime.discard(draftId);
        CheckOutcome outcome = check(v);
        FormVersion active = formVersions.activate(draftId);
        if (!leftovers.isEmpty()) {
            active.setPlaceholderConfirmation(new org.example.app.domain.PlaceholderConfirmation(placeholderReason.trim(),
                    actor == null || actor.isBlank() ? "unknown" : actor, clock.instant(), leftovers.size()));
            formVersions.update(active);
        }

        if (remember) {
            for (PolicyValidity r : active.getValidity()) {
                if (PolicyValidity.ENTERED.equals(r.source())) catalog.putIfAbsent(r);
            }
        }
        if (retireOthers) {
            for (FormVersion other : formVersions.listActive()) {
                if (!other.getId().equals(draftId) && other.getTemplateKey().equals(active.getTemplateKey())) {
                    formVersions.retire(other.getId());
                }
            }
        }
        logger.info("Draft {} activated: {}", draftId, active.getTemplateKey());
        return new UploadResult(active, outcome.form.getBlocks().size(), outcome.form.questions().size(),
                outcome.dryRuns, outcome.warnings);
    }

    /** The placeholders the scanner finds in the template of this version. */
    public List<PlaceholderScanner.Finding> placeholders(FormVersion v) {
        return PlaceholderScanner.scan(v.getTemplateJson(), v.getTemplateKey());
    }

    /** The form as a tablet would show it, for the admin to read before activation. Works for drafts (institution name is a placeholder). */
    public FormDefinition preview(String id) {
        FormVersion v = formVersions.get(id);
        return runtime.formFor(v, new SessionContext("Patient/preview", "Organization/preview").institutionName("Musterklinik"));
    }

    // ---- the check shared by both ways ----

    private record CheckOutcome(FormDefinition form, List<String> dryRuns, List<String> warnings) { }

    /** Builds the form and runs both dry runs. @throws FormCheckFailedException with every problem (the engine is discarded) */
    private CheckOutcome check(FormVersion candidate) {
        String id = candidate.getId();
        List<CheckProblem> problems = new ArrayList<>();
        try {
            FormDefinition form = runtime.formFor(candidate, dryRunContext());
            List<String> dryRuns = new ArrayList<>();
            List<String> warnings = new ArrayList<>();

            if (form.questions().isEmpty()) {
                problems.add(new CheckProblem("form", "The template has no questions"));
            } else {
                dryRun("all questions YES", candidate, form, true, problems, warnings, dryRuns);
                dryRun("only mandatory questions YES", candidate, form, false, problems, warnings, dryRuns);
            }
            if (!problems.isEmpty()) {
                runtime.discard(id);
                throw new FormCheckFailedException(problems);
            }
            return new CheckOutcome(form, dryRuns, warnings);
        } catch (FormCheckFailedException e) {
            throw e;
        } catch (RuntimeException e) {
            runtime.discard(id);
            logger.warn("Check failed, the engine could not use it: {}", e.toString());
            problems.add(new CheckProblem("engine", "Template and profile cannot be used together: " + rootMessage(e)));
            throw new FormCheckFailedException(problems);
        }
    }

    /** The policies of the template with validity from the catalog (source CATALOG) or without (MISSING). */
    private List<PolicyValidity> rowsFor(String templateJson, String key, List<CheckProblem> problems) {
        List<TemplatePolicyScanner.TemplatePolicy> found;
        try {
            found = policyInspector.policies(templateJson, key);
        } catch (Exception e) {
            problems.add(new CheckProblem("template", "The policies of the template cannot be read: " + rootMessage(e)));
            return List.of();
        }
        List<PolicyValidity> rows = new ArrayList<>();
        for (TemplatePolicyScanner.TemplatePolicy p : found) {
            java.util.Optional<PolicyValidity> known = catalog.find(p.code());
            String display = p.label() != null && !p.label().isBlank() ? p.label() : known.map(PolicyValidity::display).orElse(null);
            rows.add(known.map(k -> new PolicyValidity(p.code(), display, k.durationYears(), k.inclusiveEndDay(), p.modules(), PolicyValidity.CATALOG))
                    .orElseGet(() -> new PolicyValidity(p.code(), display, null, null, p.modules(), PolicyValidity.MISSING)));
        }
        return rows;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static List<TemplatePolicyScanner.TemplatePolicy> policiesFromExchangeFormat(String templateJson, String key) throws Exception {
        return TemplatePolicyScanner.scan(new ConsentTemplateLoader().loadFromString(templateJson), key);
    }

    private void dryRun(String name, FormVersion candidate, FormDefinition form, boolean allYes,
                        List<CheckProblem> problems, List<String> warnings, List<String> dryRuns) {
        String stage = "dry run (" + name + ")";
        TabletSubmission submission = new TabletSubmission();
        submission.setIdempotencyKey("dry-run");
        for (FormBlock q : form.questions()) {
            submission.getAnswers().put(q.getModuleKey(), allYes || q.isMandatory() ? Answer.YES : Answer.NO);
        }
        SignaturePayload sp = new SignaturePayload();
        sp.setSignerName("Dry Run");
        sp.setFormat("png");
        sp.setImageBase64(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
        submission.setSignature(sp);
        submission.setSignedAt(clock.instant().minusSeconds(5));

        ConsentRequest request;
        try {
            request = new SubmissionMapper(clock).toRequest(form, dryRunContext(), submission);
        } catch (SubmissionRejectedException e) {
            e.getProblems().forEach(p -> problems.add(new CheckProblem(stage, p.getCode() + " " + p.getMessage())));
            return;
        }

        AssembledConsent result;
        try {
            result = runtime.assemble(candidate, request);
        } catch (RuntimeException e) {
            problems.add(new CheckProblem(stage, "The Consent could not be built: " + rootMessage(e)));
            return;
        }
        if (result.getConsentJson() == null || result.getConsentJson().isBlank()) {
            problems.add(new CheckProblem(stage, "The engine returned no Consent"));
        } else if (!result.isValid()) {
            result.getMessages().forEach(m -> problems.add(new CheckProblem(stage, m)));
            if (result.getMessages().isEmpty()) problems.add(new CheckProblem(stage, "The Consent is not valid"));
        } else {
            dryRuns.add(name + ": valid");
            result.getMessages().forEach(m -> warnings.add(stage + ": " + m));
        }
    }

    private String chooseTemplate(String templateJson, String requested, List<CheckProblem> problems) {
        List<String> keys;
        try {
            keys = inspector.templateKeys(templateJson);
        } catch (Exception e) {
            problems.add(new CheckProblem("template", "Not a readable exchange format definition: " + rootMessage(e)));
            return null;
        }
        if (keys == null || keys.isEmpty()) {
            problems.add(new CheckProblem("template", "The file contains no consent template"));
            return null;
        }
        if (requested == null || requested.isBlank()) {
            if (keys.size() == 1) return keys.get(0);
            problems.add(new CheckProblem("template", "The file contains several templates, choose one of: " + keys));
            return null;
        }
        if (!keys.contains(requested.trim())) {
            problems.add(new CheckProblem("template", "Template '" + requested + "' is not in the file. Available: " + keys));
            return null;
        }
        return requested.trim();
    }

    private static List<String> keysFromExchangeFormat(String templateJson) throws Exception {
        ExchangeFormatDefinition definition = new ConsentTemplateLoader().loadFromString(templateJson);
        List<ConsentTemplate> templates = definition.getTemplatesConsentTemplate();
        if (templates == null) return List.of();
        return templates.stream().map(t -> t.getDomainName() + ";" + t.getName() + ";" + t.getVersion()).toList();
    }

    private static SessionContext dryRunContext() {
        return new SessionContext("Patient/dry-run", "Organization/dry-run").institutionName("Dry Run Institution");
    }

    private static String decode(String what, byte[] bytes, List<CheckProblem> problems) {
        if (bytes == null || bytes.length == 0) {
            problems.add(new CheckProblem(what, "The " + what + " file is missing or empty"));
            return null;
        }
        if (bytes.length > MAX_FILE_BYTES) {
            problems.add(new CheckProblem(what, "The " + what + " file is larger than " + (MAX_FILE_BYTES / 1024 / 1024) + " MB"));
            return null;
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) text = text.substring(1);
        if (!text.stripLeading().startsWith("{")) {
            problems.add(new CheckProblem(what, "The " + what + " file is not a JSON object"));
            return null;
        }
        return text;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = Objects.requireNonNull(e);
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }
}
