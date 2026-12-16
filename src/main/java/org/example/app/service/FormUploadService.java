package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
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

    private final FormVersionService formVersions;
    private final FormRuntime runtime;
    private final Clock clock;
    private final TemplateInspector inspector;

    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock) {
        this(formVersions, runtime, clock, FormUploadService::keysFromExchangeFormat);
    }

    public FormUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock,
                             TemplateInspector inspector) {
        this.formVersions = formVersions;
        this.runtime = runtime;
        this.clock = clock;
        this.inspector = inspector;
    }

    /**
     * @param templateKey "domain;name;version". May be null when the file holds exactly one template.
     * @throws FormCheckFailedException with every problem found (nothing is stored)
     */
    public UploadResult upload(byte[] templateBytes, byte[] profileBytes, String templateKey) {
        List<CheckProblem> problems = new ArrayList<>();
        String templateJson = decode("template", templateBytes, problems);
        String profileJson = decode("profile", profileBytes, problems);
        if (!problems.isEmpty()) throw new FormCheckFailedException(problems);

        // 1. the template file: readable, and which template inside it
        String key = chooseTemplate(templateJson, templateKey, problems);
        if (key == null) throw new FormCheckFailedException(problems);

        // 2. the engine builds the form from template and profile
        String id = formVersions.newId();
        FormVersion candidate = new FormVersion(id, key, templateJson, profileJson,
                FormVersionStatus.ACTIVE, clock.instant());
        try {
            FormDefinition form = runtime.formFor(candidate, dryRunContext());
            List<String> dryRuns = new ArrayList<>();
            List<String> warnings = new ArrayList<>();

            if (form.questions().isEmpty()) {
                problems.add(new CheckProblem("form", "The template has no questions"));
            } else {
                // 3. dry runs
                dryRun("all questions YES", candidate, form, true, problems, warnings, dryRuns);
                dryRun("only mandatory questions YES", candidate, form, false, problems, warnings, dryRuns);
            }
            if (!problems.isEmpty()) {
                runtime.discard(id);
                throw new FormCheckFailedException(problems);
            }

            FormVersion stored = formVersions.register(id, key, templateJson, profileJson);
            logger.info("Form version {} accepted: {} (template {}, profile {})", id, key,
                    stored.getTemplateSha256(), stored.getProfileSha256());
            return new UploadResult(stored, form.getBlocks().size(), form.questions().size(), dryRuns, warnings);
        } catch (FormCheckFailedException e) {
            throw e;
        } catch (RuntimeException e) {
            runtime.discard(id);
            logger.warn("Upload rejected, the engine could not use it: {}", e.toString());
            problems.add(new CheckProblem("engine", "Template and profile cannot be used together: " + rootMessage(e)));
            throw new FormCheckFailedException(problems);
        }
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
