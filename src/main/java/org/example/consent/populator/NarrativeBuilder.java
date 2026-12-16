package org.example.consent.populator;

import org.apache.commons.text.StringEscapeUtils;
import org.example.consent.model.*;
import org.hl7.fhir.r4.model.Narrative;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the human-readable narrative (text.div) for the Consent resource
 * Responsibility: Generate HTML narrative with placeholder replacement and decision status
 *
 * FIXED: All placeholders have fallback values to prevent raw brackets in output
 * FIXED: Properly escapes ONLY user-provided content, not HTML structure
 * FIXED: Conditional placeholder removal uses proper greedy matching
 * FIXED: Supports full ISO 8601 duration formatting via PeriodCalculator
 */
public class NarrativeBuilder {

    private static final Logger logger = LoggerFactory.getLogger(NarrativeBuilder.class);

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter
            .ofPattern("dd.MM.yyyy")
            .withZone(ZoneId.systemDefault());

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\[([^\\]]+)\\]");
    private static final Pattern SECTION_PATTERN = Pattern.compile("^(\\d+(?:\\.\\d+)*)\\.");
    private static final Pattern CONDITIONAL_PATTERN = Pattern.compile("\\[falls zutreffend:\\s*([^\\]]*?)\\]");

    // Default fallback values
    private static final String DEFAULT_PATIENT_NAME = "Patient/Patientin";
    private static final String DEFAULT_INSTITUTION_NAME = "Ihre behandelnde Einrichtung";
    private static final String DEFAULT_ORGANIZATION_NAME = "Ihre Organisation";
    private static final String DEFAULT_SECTION = "Abschnitt";

    private final ModuleResolver moduleResolver;
    private final PeriodCalculator periodCalculator;

    public NarrativeBuilder(ModuleResolver moduleResolver) {
        this.moduleResolver = moduleResolver;
        this.periodCalculator = new PeriodCalculator();
    }

    /**
     * Build dynamic narrative with placeholder replacement and decision status
     */
    public Narrative build(ConsentTemplate consentTemplate, ConsentRequest request,
                           TemplateConfiguration config) {
        Narrative narrative = new Narrative();
        narrative.setStatus(Narrative.NarrativeStatus.GENERATED);

        Date consentDate = request.getConsentDate() != null ?
                request.getConsentDate() : new Date();

        Map<String, ModuleDecision> decisionMap = buildDecisionMap(request);

        // Build the HTML content
        String htmlContent = buildHtmlContent(consentTemplate, request, decisionMap, config, consentDate);

        // Clean the HTML
        String finalHtml = cleanHtml(htmlContent);

        // Log for debugging
        logger.debug("Final HTML length: {}", finalHtml.length());
        logger.debug("Final HTML preview: {}", finalHtml.length() > 200 ? finalHtml.substring(0, 200) + "..." : finalHtml);

        // Check for remaining placeholders
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(finalHtml);
        List<String> remaining = new ArrayList<>();
        while (matcher.find()) {
            remaining.add(matcher.group(0));
        }
        if (!remaining.isEmpty()) {
            logger.warn("Unreplaced placeholders: {}", remaining);
        }

        try {
            narrative.setDivAsString(finalHtml);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Narrative is not valid XHTML - refusing to create a consent without the full consent text", e);
        }

        return narrative;
    }

    /**
     * Build the HTML content as a string
     */
    private String buildHtmlContent(ConsentTemplate consentTemplate, ConsentRequest request,
                                    Map<String, ModuleDecision> decisionMap,
                                    TemplateConfiguration config, Date consentDate) {
        StringBuilder html = new StringBuilder();
        html.append("<div xmlns=\"http://www.w3.org/1999/xhtml\">");

        // Add header
        if (consentTemplate.getHeader() != null) {
            html.append(replacePlaceholders(consentTemplate.getHeader(), consentTemplate,
                    request, true, config, consentDate));
        }

        // Add title
        if (consentTemplate.getTitle() != null) {
            html.append(replacePlaceholders(consentTemplate.getTitle(), consentTemplate,
                    request, true, config, consentDate));
        }

        // Add modules
        if (consentTemplate.getModulesAssignedConsentModule() != null) {
            List<ModuleAssignment> sortedModules = new ArrayList<>(consentTemplate.getModulesAssignedConsentModule());
            sortedModules.sort(Comparator.comparingInt(ModuleAssignment::getOrderNumber));

            for (ModuleAssignment assignment : sortedModules) {
                ConsentModule module = moduleResolver.getModule(assignment.getModuleKey());
                if (module != null) {
                    ModuleDecision decision = decisionMap.get(assignment.getModuleKey());
                    String status = decision != null ? decision.getStatus() : "DECLINED";
                    boolean isAccepted = "ACCEPTED".equals(status);

                    html.append(buildModuleContent(module, isAccepted, status, consentTemplate,
                            request, config, consentDate));
                }
            }
        }

        html.append("</div>");
        return html.toString();
    }

    /**
     * Build content for a single module
     */
    private String buildModuleContent(ConsentModule module, boolean isAccepted, String status,
                                      ConsentTemplate consentTemplate, ConsentRequest request,
                                      TemplateConfiguration config, Date consentDate) {
        StringBuilder html = new StringBuilder();

        // Add title
        if (module.getTitle() != null) {
            html.append(replacePlaceholders(module.getTitle(), consentTemplate, request,
                    true, config, consentDate));
        }

        // Add text. The wording is always rendered in full ("[falls zutreffend: ...]" kept), exactly as
        // the form showed it to the patient. Only the label below depends on the decision. Info modules
        // have no decision, so passing the decision here used to strip words such as "und Biomaterialien".
        String text = module.getText() != null ?
                replacePlaceholders(module.getText(), consentTemplate, request,
                        true, config, consentDate) : "";

        // If intro module, just add text
        if (ModuleTypeDetector.isIntroModule(module)) {
            html.append(text);
            return html.toString();
        }

        // For decision modules, wrap with status
        String statusText = isAccepted ? "✓ ICH WILLIGE EIN" : "✗ ICH WILLIGE NICHT EIN";
        String statusColor = isAccepted ? "#4CAF50" : "#f44336";

        html.append("<div style=\"border-left: 4px solid ")
                .append(statusColor)
                .append("; padding-left: 10px; margin: 10px 0;\">");
        html.append("<div style=\"font-weight: bold; color: ")
                .append(statusColor)
                .append(";\">")
                .append(statusText)
                .append("</div>");
        html.append(text);
        html.append("</div>");

        return html.toString();
    }

    private Map<String, ModuleDecision> buildDecisionMap(ConsentRequest request) {
        Map<String, ModuleDecision> decisionMap = new HashMap<>();
        if (request.getModuleDecisions() != null) {
            for (ModuleDecision decision : request.getModuleDecisions()) {
                decisionMap.put(decision.getModuleKey(), decision);
            }
        }
        return decisionMap;
    }

    /**
     * Replace placeholders with actual values
     * FIXED: Escapes ONLY user-provided content, not HTML structure
     * FIXED: Conditional placeholder removal uses proper greedy matching
     */
    private String replacePlaceholders(String text, ConsentTemplate consentTemplate,
                                       ConsentRequest request, boolean isAccepted,
                                       TemplateConfiguration config, Date consentDate) {
        if (text == null) return "";

        String result = normalizeTemplateHtml(text);

        // 1. Institution name
        String institutionName = request.getInstitutionName() != null ?
                StringEscapeUtils.escapeHtml4(request.getInstitutionName()) : DEFAULT_INSTITUTION_NAME;
        String escapedInstitution = Matcher.quoteReplacement(institutionName);
        // covers "[Name der behandelnden Einrichtung]", "[der/dem Name der …]", "[in der/im Name der …]", "[Name der Einrichtung]"
        result = result.replaceAll("\\[[^\\]\\[]*?Name der (?:behandelnden )?Einrichtung\\]", escapedInstitution);
        result = result.replaceAll("\\[Universitätsklinikum\\]", escapedInstitution);

        // 2. Conditional placeholders
        result = replaceConditionalPlaceholders(result, isAccepted);

        // 3. Section numbering
        result = replaceSectionNumbering(result, consentTemplate);

        // 4. Date
        String formattedDate = DATE_FORMATTER.format(consentDate.toInstant());
        result = result.replaceAll("\\[Datum der Unterschrift\\]", formattedDate);
        result = result.replaceAll("\\[Datum\\]", formattedDate);

        // 5. Patient name
        String patientName = request.getPatientName() != null ?
                StringEscapeUtils.escapeHtml4(request.getPatientName()) : DEFAULT_PATIENT_NAME;
        String escapedName = Matcher.quoteReplacement(patientName);
        result = result.replaceAll("\\[Name des Patienten\\]", escapedName);
        result = result.replaceAll("\\[Name der Patientin\\]", escapedName);
        result = result.replaceAll("\\[Name der/des Patienten\\]", escapedName);

        // 6. Organization
        String organizationName = request.getOrganizationName() != null ?
                StringEscapeUtils.escapeHtml4(request.getOrganizationName()) : DEFAULT_ORGANIZATION_NAME;
        String escapedOrg = Matcher.quoteReplacement(organizationName);
        result = result.replaceAll("\\[Organisation\\]", escapedOrg);
        result = result.replaceAll("\\[zuständige Stelle\\]", escapedOrg);

        // 7. Validity period - using PeriodCalculator
        String validityText = periodCalculator.formatValidityPeriod(config.validityPeriod);
        if (validityText == null || validityText.isEmpty()) {
            validityText = "30 Jahre";
        }
        result = result.replaceAll("\\[Gültigkeitsdauer\\]", validityText);
        result = result.replaceAll("\\[Geltungsdauer\\]", validityText);

        // 8. Module count
        if (consentTemplate.getModulesAssignedConsentModule() != null) {
            int totalModules = consentTemplate.getModulesAssignedConsentModule().size();
            result = result.replaceAll("\\[Anzahl der Module\\]", String.valueOf(totalModules));
        }

        // 9. Remove any remaining placeholders
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(result);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String placeholder = matcher.group(0);
            logger.warn("Removing unhandled placeholder: {}", placeholder);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(""));
        }
        matcher.appendTail(sb);
        result = sb.toString();

        return result;
    }

    /**
     * Replace conditional placeholders
     * FIXED: Properly removes [falls zutreffend] and all following content for declined decisions
     * FIXED: Keeps content for accepted decisions
     */
    private String replaceConditionalPlaceholders(String text, boolean isAccepted) {
        if (text == null) return "";

        String result = text;
        // Template defect (e.g. module BIOMAT_Zusatzentnahme): "[Falls zutreffend: ..." without a closing "]".
        // Drop only the marker and keep the sentence; the module's own accept/decline decides the label.
        result = result.replaceAll("(?i)\\[\\s*falls zutreffend:\\s*(?![^\\]]*\\])", "");

        // Handle: [falls zutreffend: content]
        // For ACCEPTED: replace with content
        // For DECLINED: remove entirely
        Matcher matcher = CONDITIONAL_PATTERN.matcher(result);
        StringBuffer sb = new StringBuffer();

        while (matcher.find()) {
            String content = matcher.group(1).trim();
            String replacement = isAccepted ? content : "";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        result = sb.toString();

        // Handle [falls zutreffend] without colon
        if (isAccepted) {
            // For ACCEPTED: remove just the token, keep the content that follows
            result = result.replaceAll("\\[falls zutreffend\\]\\s*", "");
        } else {
            // For DECLINED: remove the token AND all content that follows until the next HTML element
            result = result.replaceAll("\\[falls zutreffend\\][^<]*?(?:<[^>]*>)*?[^<]*", "");

            // Clean up any leftover whitespace or punctuation
            result = result.replaceAll("\\s*,\\s*", ", ");
            result = result.replaceAll("\\s+\\.", ".");
            result = result.replaceAll("\\s+", " ");

            // If there are still remnants, try a different approach
            Pattern aggressivePattern = Pattern.compile(
                    "\\[falls zutreffend\\][^;.,!?<>]*[;.,!?]?",
                    Pattern.DOTALL
            );
            result = aggressivePattern.matcher(result).replaceAll("");
        }

        // Handle "Falls zutreffend:" without brackets (plain text)
        if (!isAccepted) {
            result = result.replaceAll("Falls zutreffend:[^<]*?(?:<[^>]*>)*?[^<]*", "");
            result = result.replaceAll("Falls zutreffend[^<]*?(?:<[^>]*>)*?[^<]*", "");
        }

        return result;
    }

    private String replaceSectionNumbering(String text, ConsentTemplate consentTemplate) {
        if (text == null) return "";

        String result = text;
        result = result.replaceAll("\\[NUMMERIERUNG ANPASSEN\\]", DEFAULT_SECTION);
        return result;
    }

    /**
     * Clean HTML - ensures valid XHTML
     * FIXED: Does NOT escape HTML tags - only ensures well-formed structure
     */
    private String cleanHtml(String html) {
        if (html == null || html.isBlank()) {
            throw new IllegalStateException("Narrative HTML is empty");
        }
        Document doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings()
                .syntax(Document.OutputSettings.Syntax.xml)        // <br> -> <br />
                .escapeMode(Entities.EscapeMode.xhtml)             // &nbsp; -> numeric entity
                .charset("UTF-8")
                .prettyPrint(false);

        String result = doc.body().html();
        if (!result.startsWith("<div xmlns=\"http://www.w3.org/1999/xhtml\"")) {
            result = "<div xmlns=\"http://www.w3.org/1999/xhtml\">" + result + "</div>";
        }
        return result;
    }

    /** MII/gICS templates mark fill-in fields with a red highlight. Remove that markup
     *  so that "[<span style=...>Name</span>]" becomes the plain text "[Name]". */
    private String normalizeTemplateHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        Document doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings().prettyPrint(false);

        for (Element el : doc.select("[style*=\"rgb(240\"]")) {
            if ("span".equals(el.tagName())) {
                el.unwrap();              // drop the span, keep its text
            } else {
                el.removeAttr("style");   // e.g. <strong style="..."> keeps its bold
            }
        }

        String out = doc.body().html();

        // "</strong><strong>" splits left behind by the highlight -> merge again
        String prev;
        do {
            prev = out;
            out = out.replaceAll("</(strong|em|b|i|u)>(\\s*)<\\1>", "$2");
        } while (!out.equals(prev));
        return out;
    }

    public String renderFragment(String rawHtml,
                                 ConsentTemplate consentTemplate,
                                 ConsentRequest request,
                                 TemplateConfiguration config) {
        if (rawHtml == null || rawHtml.isBlank()) {
            return "";
        }
        ConsentRequest effectiveRequest = request != null ? request : new ConsentRequest();
        Date effectiveDate = effectiveRequest.getConsentDate() != null
                ? effectiveRequest.getConsentDate()
                : new Date();
        return replacePlaceholders(rawHtml, consentTemplate, effectiveRequest, true, config, effectiveDate);
    }
}