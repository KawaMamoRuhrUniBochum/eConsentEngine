package org.example.app.service;

import org.example.app.domain.*;
import org.example.app.pdf.ConsentPdfRenderer;
import org.example.app.pdf.HtmlToBlocks;
import org.example.app.pdf.PdfDocumentModel;
import org.example.app.pdf.seal.PdfSealer;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.PdfStore;
import org.example.app.store.SessionStore;
import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.submission.Answer;
import org.example.consent.submission.SessionContext;
import org.example.consent.submission.SignaturePayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Creates the PDF of a complete consent (text, answers, both signatures), seals it, stores it once and
 * checks PDFs against what was stored. The SHA-256 is taken over the final bytes (after sealing).
 */
public class ConsentPdfService {

    private static final Logger logger = LoggerFactory.getLogger(ConsentPdfService.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'Uhr' (z)");
    private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

    /** What a check of an uploaded PDF found. `known` is true only for exactly the stored bytes. */
    public record Verification(boolean known, String sha256, String consentId, java.time.Instant createdAt, boolean sealed) { }

    private final ConsentStore consents;
    private final SessionStore sessions;
    private final FormVersionStore formVersions;
    private final FormRuntime runtime;
    private final PdfStore pdfs;
    private final ConsentPdfRenderer renderer;
    private final PdfSealer sealer;
    private final Clock clock;

    public ConsentPdfService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions, FormRuntime runtime,
                             PdfStore pdfs, ConsentPdfRenderer renderer, PdfSealer sealer, Clock clock) {
        this.consents = consents;
        this.sessions = sessions;
        this.formVersions = formVersions;
        this.runtime = runtime;
        this.pdfs = pdfs;
        this.renderer = renderer;
        this.sealer = sealer;
        this.clock = clock;
    }

    /** The stored PDF, if there is one. */
    public Optional<ConsentPdf> find(String consentId) { return pdfs.findByConsent(consentId); }

    /**
     * The PDF of the consent; created on the first call. Only a complete consent (both signatures) gets one.
     * @throws NotFoundException unknown consent
     * @throws ConflictException the consent is not complete
     */
    public ConsentPdf ensure(String consentId) {
        Optional<ConsentPdf> existing = pdfs.findByConsent(consentId);
        if (existing.isPresent()) return existing.get();

        StoredConsent c = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
        if (c.getWorkflowState() != WorkflowState.COMPLETE) {
            throw new ConflictException("The PDF is created when patient and informing person have both signed (state "
                    + c.getWorkflowState() + ")");
        }
        PdfDocumentModel model = modelOf(c);
        byte[] raw = renderer.render(model);
        boolean revocation = sessions.find(c.getSessionId()).map(ConsentSession::isRevocation).orElse(false);
        PdfSealer.Result sealed = sealer.seal(raw, (revocation ? "Widerruf " : "Einwilligung ") + c.getId());
        ConsentPdf made = new ConsentPdf(consentId, sealed.pdf(), sha256(sealed.pdf()), sealed.sealed(),
                sealed.description(), clock.instant());
        ConsentPdf stored = pdfs.saveIfAbsent(made);
        if (stored == made) logger.info("PDF for consent {} created: {} bytes, sha256 {}, {}", consentId, made.getSize(), made.getSha256(), made.getSealDescription());
        return stored;
    }

    /** Like {@link #ensure} for use after countersigning: a failure is logged, the consent stays complete, `ensure` can be repeated. */
    public void tryEnsure(String consentId) {
        try {
            ensure(consentId);
        } catch (RuntimeException e) {
            logger.error("PDF for consent {} could not be created, it can be requested again", consentId, e);
        }
    }

    public Verification verify(byte[] pdf) {
        String hash = sha256(pdf);
        return pdfs.findBySha256(hash)
                .map(p -> new Verification(true, hash, p.getConsentId(), p.getCreatedAt(), p.isSealed()))
                .orElse(new Verification(false, hash, null, null, false));
    }

    // ---- building the model ----

    PdfDocumentModel modelOf(StoredConsent c) {
        ConsentSession s = sessions.find(c.getSessionId()).orElseThrow(() -> new NotFoundException("Session not found: " + c.getSessionId()));
        FormVersion version = formVersions.find(c.getFormVersionId()).orElseThrow(() -> new NotFoundException("Form version not found: " + c.getFormVersionId()));

        List<String> header = new ArrayList<>();
        header.add("Patient/in: " + nz(s.getPatientName()) + (isBlank(s.getPatientName()) ? "" : "  ·  ") + s.getPatientRef());
        header.add("Einrichtung: " + nz(s.getInstitutionName()));
        header.add("Formular: " + version.getTemplateKey());
        if (s.getGuardianCount() != null)
            header.add("Einwilligung durch " + (s.getGuardianCount() == 2 ? "beide Sorgeberechtigte" : "eine sorgeberechtigte Person") + " für die oben genannte Person");
        header.add("Einwilligung Nr. " + c.getId());

        List<PdfDocumentModel.AnswerLine> answers = new ArrayList<>();
        FormDefinition form = runtime.formFor(version, new SessionContext(s.getPatientRef(), s.getOrganizationRef())
                .patientName(s.getPatientName()).institutionName(s.getInstitutionName()));
        Map<String, Answer> given = c.getSubmission() != null ? c.getSubmission().getAnswers() : Map.of();
        for (FormBlock b : form.getBlocks()) {
            if (!b.isQuestion()) continue;
            Answer a = given.get(b.getModuleKey());
            answers.add(new PdfDocumentModel.AnswerLine(readableName(b) + (b.isMandatory() ? " (erforderlich)" : ""),
                    a == Answer.YES ? "Ja" : a == Answer.NO ? "Nein" : "–"));
        }

        List<PdfDocumentModel.SignatureSection> sigs = new ArrayList<>();
        SignaturePayload ps = c.getSubmission() != null ? c.getSubmission().getSignature() : null;
        SignaturePayload ps2 = c.getSubmission() != null ? c.getSubmission().getSecondSignature() : null;
        boolean guardians = s.getGuardianCount() != null;
        if (ps != null) {
            String title = !guardians ? "Patientin / Patient" : s.getGuardianCount() == 2 ? "Sorgeberechtigte/r 1" : "Sorgeberechtigte/r";
            sigs.add(new PdfDocumentModel.SignatureSection(title, nz(ps.getSignerName()), null,
                    when(c.getSignedAt()), decode(ps.getImageBase64()), "Unterschrift im Format " + nz(ps.getFormat()) + " nicht darstellbar"));
        }
        if (ps2 != null && guardians) {
            sigs.add(new PdfDocumentModel.SignatureSection("Sorgeberechtigte/r 2", nz(ps2.getSignerName()), null,
                    when(c.getSignedAt()), decode(ps2.getImageBase64()), "Unterschrift im Format " + nz(ps2.getFormat()) + " nicht darstellbar"));
        }
        Countersignature cs = c.getCountersignature();
        if (cs != null) {
            sigs.add(new PdfDocumentModel.SignatureSection("Aufklärende Person", cs.getSignerName(), cs.getFunction(),
                    when(cs.getSignedAt()), cs.getImageData(), "Unterschrift im Format " + cs.getFormat() + " nicht darstellbar"));
        }

        Map<String, String> meta = new java.util.LinkedHashMap<>();
        List<String> dynLines = new ArrayList<>();
        addDynamics(ps, guardians && s.getGuardianCount() == 2 ? "Sorgeberechtigte/r 1" : guardians ? "Sorgeberechtigte/r" : "Patient/in", "1", dynLines, meta);
        if (guardians) addDynamics(ps2, "Sorgeberechtigte/r 2", "2", dynLines, meta);

        if (s.isRevocation()) return revocationModel(c, s, header, form, given, sigs, meta, dynLines);
        header.addAll(dynLines);

        String footer = "Einwilligung " + c.getId() + "  ·  Hash des Einwilligungstextes (SHA-256): " + nz(c.getTextHash());
        return new PdfDocumentModel("Einwilligungserklärung", header, HtmlToBlocks.convert(c.getNarrativeHtml()),
                answers, sigs, footer, clock.instant(), meta);
    }

    /** A visible line in the header and a PDF information entry (summary and SHA-256 of the stored strokes) when dynamic signature data was kept. */
    private static void addDynamics(SignaturePayload p, String who, String no, List<String> header, Map<String, String> meta) {
        if (p == null || p.getDynamics() == null) return;
        var d = p.getDynamics();
        header.add(who + ": " + d.summaryText());
        meta.put("ECONSENT_SignatureDynamics_" + no, d.summaryText() + "; SHA-256 der gespeicherten Strichdaten: " + d.strokesSha256());
    }

    /** What a Widerruf says: the answers table lines, the statement, and the consent it withdraws. */
    private record RevocationParts(StoredConsent original, List<PdfDocumentModel.AnswerLine> lines, RevocationText.Statement statement) { }

    private RevocationParts revocationParts(StoredConsent c, ConsentSession s, FormDefinition form, Map<String, Answer> given) {
        StoredConsent original = consents.find(s.getRevokesConsentId())
                .orElseThrow(() -> new NotFoundException("Consent not found: " + s.getRevokesConsentId()));
        Map<String, Answer> before = original.getSubmission() != null ? original.getSubmission().getAnswers() : Map.of();
        List<PdfDocumentModel.AnswerLine> lines = new ArrayList<>();
        List<String> revokedNames = new ArrayList<>();
        int stays = 0;
        for (FormBlock b : form.getBlocks()) {
            if (!b.isQuestion()) continue;
            boolean wasYes = before.get(b.getModuleKey()) == Answer.YES;
            boolean isYes = given.get(b.getModuleKey()) == Answer.YES;
            String name = readableName(b);
            String text;
            if (wasYes && !isYes) { text = "Widerrufen"; revokedNames.add(name); }
            else if (isYes) { text = "Ja (bleibt bestehen)"; stays++; }
            else text = "Nein";
            lines.add(new PdfDocumentModel.AnswerLine(name + (b.isMandatory() ? " (erforderlich)" : ""), text));
        }
        return new RevocationParts(original, lines, RevocationText.of(original.getSignedAt(), original.getId(), revokedNames, stays == 0));
    }

    /** The statement of a Widerruf for the detail page; empty when the consent is an ordinary one. */
    public Optional<RevocationText.Statement> revocationStatement(String consentId) {
        StoredConsent c = consents.find(consentId).orElseThrow(() -> new NotFoundException("Consent not found: " + consentId));
        ConsentSession s = sessions.find(c.getSessionId()).orElse(null);
        if (s == null || !s.isRevocation()) return Optional.empty();
        FormVersion version = formVersions.find(c.getFormVersionId()).orElseThrow(() -> new NotFoundException("Form version not found: " + c.getFormVersionId()));
        FormDefinition form = runtime.formFor(version, new SessionContext(s.getPatientRef(), s.getOrganizationRef())
                .patientName(s.getPatientName()).institutionName(s.getInstitutionName()));
        return Optional.of(revocationParts(c, s, form, c.getSubmission() != null ? c.getSubmission().getAnswers() : Map.of()).statement());
    }

    /**
     * The Widerruf: what the patient withdrew (answers table with "Widerrufen"), the fixed statement, both signatures.
     * The footer carries the hash of the statement text; the hash of the consent text belongs to the withdrawn consent.
     */
    private PdfDocumentModel revocationModel(StoredConsent c, ConsentSession s, List<String> header, FormDefinition form,
                                             Map<String, Answer> given, List<PdfDocumentModel.SignatureSection> sigs,
                                             Map<String, String> meta, List<String> dynLines) {
        RevocationParts parts = revocationParts(c, s, form, given);
        header.set(header.size() - 1, "Widerruf Nr. " + c.getId());
        header.add("Widerrufene Einwilligung Nr. " + parts.original().getId());
        header.addAll(dynLines);
        String footer = "Widerruf " + c.getId() + "  ·  Hash des Widerrufstextes (SHA-256): "
                + sha256(parts.statement().plain().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new PdfDocumentModel("Widerruf der Einwilligung", header, HtmlToBlocks.convert(parts.statement().html()),
                parts.lines(), sigs, footer, clock.instant(), meta);
    }

    /** The name the template gives the question: title, else short text, else label, else the technical module name. */
    static String readableName(FormBlock b) {
        for (String html : new String[]{b.getTitleHtml(), b.getShortText(), b.getLabel()}) {
            if (html == null || html.isBlank()) continue;
            String text = org.jsoup.Jsoup.parse(html).text().strip();
            if (!text.isEmpty()) return text.length() > 160 ? text.substring(0, 157) + "..." : text;
        }
        return nz(b.getModuleName());
    }

    private static byte[] decode(String base64) {
        try { return base64 == null ? null : Base64.getDecoder().decode(base64.trim()); } catch (IllegalArgumentException e) { return null; }
    }

    private static String when(java.time.Instant t) { return t == null ? "" : WHEN.format(t.atZone(ZONE)); }
    private static String nz(String s) { return s == null ? "" : s; }
    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
