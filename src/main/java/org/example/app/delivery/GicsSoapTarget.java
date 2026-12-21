package org.example.app.delivery;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Records the consent in gICS with the SOAP call addConsent of the consent management service (gICS handbook 7.1.1).
 * The template (domain;name;version) must exist in gICS: import the same exchange format file there. Module answers become
 * ACCEPTED or DECLINED, both signatures are sent as base64 images, the patient reference becomes the signer id.
 */
public final class GicsSoapTarget extends HttpTargetSupport {

    /** Settings that depend on the gICS domain. */
    public record Settings(String servicePath, String signerIdType, String signerIdStripPrefix, String signingPlace,
                           String templateType, String qualityControlType, String qualityControlInspector,
                           String textModuleState, String unansweredState, String alreadyExistsPattern) {
        public static final String DEFAULT_ALREADY_EXISTS = "(?i)already exist|existiert bereits|bereits vorhanden|bereits existiert|duplicate";

        public Settings(String servicePath, String signerIdType, String signerIdStripPrefix, String signingPlace,
                        String templateType, String qualityControlType, String qualityControlInspector,
                        String textModuleState, String unansweredState) {
            this(servicePath, signerIdType, signerIdStripPrefix, signingPlace, templateType, qualityControlType, qualityControlInspector,
                    textModuleState, unansweredState, DEFAULT_ALREADY_EXISTS);
        }

        public Settings(String servicePath, String signerIdType, String signerIdStripPrefix, String signingPlace,
                        String templateType, String qualityControlType, String qualityControlInspector) {
            this(servicePath, signerIdType, signerIdStripPrefix, signingPlace, templateType, qualityControlType, qualityControlInspector,
                    "ACCEPTED", "UNKNOWN");
        }
        public static Settings defaults() { return new Settings("/gics/gicsService", "Pseudonym", "Patient/", "", "CONSENT", "", "eConsent"); }
    }

    private static final String NS = "http://cm2.ttp.ganimed.icmvc.emau.org/";
    private static final Pattern FAULT = Pattern.compile("<faultstring[^>]*>(.*?)</faultstring>", Pattern.DOTALL);

    private static final java.util.Set<String> STATES = java.util.Set.of("ACCEPTED", "DECLINED", "UNKNOWN", "NOT_ASKED", "NOT_CHOSEN");

    /**
     * How a Widerruf reaches gICS: a consent of a withdrawal template (type REVOCATION) with the withdrawn modules WITHDRAWN,
     * then, depending on {@code invalidate}, the original consent is set to the quality state {@code qcType} (invalid).
     * partial / full may be null; invalidate is "full" (only when everything is withdrawn), "always" or "never".
     */
    public record Revocation(WithdrawalTemplate partial, WithdrawalTemplate full, String invalidate, String qcType) {
        public Revocation {
            if (!java.util.Set.of("full", "always", "never").contains(invalidate)) throw new IllegalArgumentException("invalidate must be full, always or never, got: " + invalidate);
            if (qcType == null || qcType.isBlank()) throw new IllegalArgumentException("the quality type that invalidates a consent is required");
        }
    }

    private final Settings s;
    private final Pattern alreadyExists;
    private volatile java.util.function.Supplier<Revocation> revocation = () -> null;

    /** Enables the gICS withdrawal; without it a Widerruf is refused with a clear message (it is not sent as a normal consent). */
    public GicsSoapTarget withRevocation(Revocation r) { this.revocation = () -> r; return this; }

    /** Like {@link #withRevocation} but asked at every Widerruf, so templates uploaded later are used without a restart (null = none). */
    public GicsSoapTarget withRevocationSource(java.util.function.Supplier<Revocation> source) { this.revocation = source; return this; }

    public GicsSoapTarget(String baseUrl, HttpClient client, HttpAuth auth, Duration timeout, Settings settings) {
        super(baseUrl, client, auth, timeout);
        this.s = settings;
        this.alreadyExists = settings.alreadyExistsPattern() == null || settings.alreadyExistsPattern().isBlank() ? null : Pattern.compile(settings.alreadyExistsPattern());
        if (settings.signerIdType() == null || settings.signerIdType().isBlank()) throw new IllegalArgumentException("signer-id-type is required");
        if (!STATES.contains(settings.textModuleState()) || !STATES.contains(settings.unansweredState()))
            throw new IllegalArgumentException("text-module-state and unanswered-state must be one of " + STATES);
        if (settings.servicePath() == null || !settings.servicePath().startsWith("/")) throw new IllegalArgumentException("service-path must start with /");
    }

    @Override public String name() { return "gics"; }

    @Override public String describe() { return "gICS " + baseUrl + s.servicePath() + " (addConsent, Teilnehmer-ID-Typ " + s.signerIdType() + ")"; }

    @Override
    public String deliver(DeliveryPayload p) throws DeliveryException {
        if (p.revokesConsentId() != null) return deliverRevocation(p);
        return sendAddConsent(p, addConsentEnvelope(p), "gICS " + p.templateKey() + " / " + signerId(p));
    }

    private String sendAddConsent(DeliveryPayload p, String envelope, String label) throws DeliveryException {
        HttpRequest req = request(baseUrl + s.servicePath())
                .header("Content-Type", "text/xml; charset=utf-8").header("SOAPAction", "\"\"").header("Accept", "text/xml")
                .POST(HttpRequest.BodyPublishers.ofString(envelope)).build();
        HttpResponse<String> res = send(req);
        String fault = faultOf(res.body());
        if (fault != null) {
            // The key of a consent is template + signer id + signing time, so "already exists" can only be this very consent:
            // an earlier attempt reached gICS but its answer was lost (time-out). That is a success, not an error.
            if (alreadyExists != null && alreadyExists.matcher(fault).find()) return label + " (war bereits vorhanden)";
            throw new DeliveryException("gICS refused the consent: " + fault, false);
        }
        int status = res.statusCode();
        if (status < 200 || status >= 300) throw new DeliveryException("gICS answered " + status + ": " + shorten(res.body()), retryable(status));
        return label;
    }

    private String deliverRevocation(DeliveryPayload p) throws DeliveryException {
        Revocation r = revocation.get();
        if (r == null) throw new DeliveryException("This consent is a Widerruf, but no gICS withdrawal template is configured "
                + "(upload them under Administration, gICS-Widerruf, or set econsent.delivery.gics.revocation.partial-template-file / full-template-file)", false);
        boolean all = p.answers().values().stream().noneMatch(Boolean::booleanValue);
        WithdrawalTemplate wt = all && r.full() != null ? r.full() : r.partial();
        if (wt == null) throw new DeliveryException("No gICS withdrawal template is configured for a " + (all ? "complete" : "partial") + " Widerruf", false);
        java.util.Set<String> policies = new java.util.LinkedHashSet<>();
        for (String module : p.withdrawnModules()) policies.addAll(p.modulePolicies().getOrDefault(module, java.util.List.of()));
        Map<String, String> states = wt.states(policies, all && wt == r.full());
        if (!WithdrawalTemplate.withdrawsSomething(states))
            throw new DeliveryException("No module of the gICS withdrawal template " + wt.key() + " covers the withdrawn policies " + policies, false);

        String done = sendAddConsent(p, addConsentEnvelope(p, wt.key(), "REVOCATION", states),
                "gICS Widerruf " + wt.key() + " / " + signerId(p));
        boolean invalidate = "always".equals(r.invalidate()) || ("full".equals(r.invalidate()) && all);
        if (invalidate) {
            if (p.revokedSignedAt() == null) throw new DeliveryException("The withdrawn consent has no signing time, it cannot be addressed in gICS", false);
            invalidateOriginal(p, r.qcType());
            done += ", Einwilligung vom " + p.revokedSignedAt() + " ungültig gesetzt";
        }
        return done;
    }

    /** setQCForConsent with the quality type that makes the original consent invalid. Repeating it is harmless. */
    void invalidateOriginal(DeliveryPayload p, String qcType) throws DeliveryException {
        HttpRequest req = request(baseUrl + s.servicePath())
                .header("Content-Type", "text/xml; charset=utf-8").header("SOAPAction", "\"\"").header("Accept", "text/xml")
                .POST(HttpRequest.BodyPublishers.ofString(setQcEnvelope(p, qcType))).build();
        HttpResponse<String> res = send(req);
        String fault = faultOf(res.body());
        if (fault != null) throw new DeliveryException("gICS refused to invalidate the withdrawn consent: " + fault, false);
        int status = res.statusCode();
        if (status < 200 || status >= 300) throw new DeliveryException("gICS answered " + status + ": " + shorten(res.body()), retryable(status));
    }

    String setQcEnvelope(DeliveryPayload p, String qcType) throws DeliveryException {
        String[] t = split(p.templateKey(), "template " + p.templateKey());
        String signer = signerId(p);
        StringBuilder x = new StringBuilder(1024);
        x.append("<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:cm2=\"").append(NS).append("\">")
                .append("<soapenv:Header/><soapenv:Body><cm2:setQCForConsent><consentKey><consentDate>").append(p.revokedSignedAt())
                .append("</consentDate><consentTemplateKey>");
        key(x, t);
        x.append("</consentTemplateKey><signerIds><id>").append(esc(signer)).append("</id><idType>").append(esc(s.signerIdType()))
                .append("</idType></signerIds></consentKey><qc><comment>")
                .append(esc("Widerrufen durch Widerruf " + p.consentId() + " (eConsent)"))
                .append("</comment><date>").append(p.countersignedAt() != null ? p.countersignedAt() : p.signedAt())
                .append("</date><inspector>").append(esc(s.qualityControlInspector())).append("</inspector><type>").append(esc(qcType))
                .append("</type></qc></cm2:setQCForConsent></soapenv:Body></soapenv:Envelope>");
        return x.toString();
    }

    /**
     * A state for EVERY module of the template, because gICS refuses a consent with "missing module": answered modules are
     * ACCEPTED or DECLINED, text-only modules (no policies) get {@code text-module-state}, a question that has no answer gets
     * {@code unanswered-state}. Without the module list of the template only the answered modules are sent.
     */
    Map<String, String> moduleStates(DeliveryPayload p) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (DeliveryPayload.ModuleRef m : p.modules() == null ? java.util.List.<DeliveryPayload.ModuleRef>of() : p.modules()) {
            Boolean a = p.answers().get(m.key());
            out.put(m.key(), a != null ? (a ? "ACCEPTED" : "DECLINED") : m.hasPolicies() ? s.unansweredState() : s.textModuleState());
        }
        p.answers().forEach((k, a) -> out.putIfAbsent(k, a ? "ACCEPTED" : "DECLINED"));
        return out;
    }

    String signerId(DeliveryPayload p) {
        String id = p.patientRef() == null ? "" : p.patientRef().trim();
        String prefix = s.signerIdStripPrefix();
        if (prefix != null && !prefix.isEmpty() && id.startsWith(prefix)) id = id.substring(prefix.length());
        return id;
    }

    /** The SOAP request. The order of the elements is the order of the gICS schema (handbook listing 7.1). */
    String addConsentEnvelope(DeliveryPayload p) throws DeliveryException {
        return addConsentEnvelope(p, p.templateKey(), s.templateType(), moduleStates(p));
    }

    String addConsentEnvelope(DeliveryPayload p, String templateKey, String templateType, Map<String, String> states) throws DeliveryException {
        String[] t = split(templateKey, "template " + templateKey);
        String signer = signerId(p);
        if (signer.isEmpty()) throw new DeliveryException("The patient reference is empty, gICS needs a signer id", false);
        if (p.signedAt() == null) throw new DeliveryException("The consent has no signing time", false);

        String place = !s.signingPlace().isBlank() ? s.signingPlace() : p.institutionName() == null ? "" : p.institutionName();
        StringBuilder x = new StringBuilder(4096);
        x.append("<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:cm2=\"").append(NS).append("\">")
                .append("<soapenv:Header/><soapenv:Body><cm2:addConsent><consent>");
        x.append("<key><consentDate>").append(p.signedAt()).append("</consentDate><consentTemplateKey>");
        key(x, t);
        x.append("</consentTemplateKey><signerIds><id>").append(esc(signer)).append("</id><idType>").append(esc(s.signerIdType()))
                .append("</idType></signerIds></key>");
        x.append("<moduleStates>");
        for (Map.Entry<String, String> a : states.entrySet()) {
            String[] m = split(a.getKey(), "module " + a.getKey());
            x.append("<entry><key>");
            key(x, m);
            x.append("</key><value><consentState>").append(a.getValue()).append("</consentState></value></entry>");
        }
        x.append("</moduleStates>");
        x.append("<patientSignatureIsFromGuardian>false</patientSignatureIsFromGuardian>");
        x.append("<patientSigningDate>").append(p.signedAt()).append("</patientSigningDate>");
        if (!place.isBlank()) x.append("<patientSigningPlace>").append(esc(place)).append("</patientSigningPlace>");
        boolean physicianAllowed = !"REVOCATION".equals(templateType); // gICS withdrawal templates take the participant's signature only
        if (p.countersignerName() != null && physicianAllowed) {
            String doctor = p.countersignerName() + (p.countersignerFunction() == null || p.countersignerFunction().isBlank() ? "" : ", " + p.countersignerFunction());
            x.append("<physicianId>").append(esc(doctor)).append("</physicianId>");
            if (p.countersignedAt() != null) x.append("<physicianSigningDate>").append(p.countersignedAt()).append("</physicianSigningDate>");
            if (!place.isBlank()) x.append("<physicianSigningPlace>").append(esc(place)).append("</physicianSigningPlace>");
        }
        if (!s.qualityControlType().isBlank()) {
            x.append("<qualityControl><comment>").append(esc("Automatisch übernommen aus eConsent, Einwilligung " + p.consentId()))
                    .append("</comment><date>").append(p.countersignedAt() != null ? p.countersignedAt() : p.signedAt())
                    .append("</date><inspector>").append(esc(s.qualityControlInspector())).append("</inspector><type>")
                    .append(esc(s.qualityControlType())).append("</type></qualityControl>");
        }
        x.append("<templateType>").append(esc(templateType)).append("</templateType>");
        x.append("<updateDate>").append(p.signedAt()).append("</updateDate><validFromDate>").append(p.signedAt()).append("</validFromDate>");
        if (p.patientSignatureBase64() != null && !p.patientSignatureBase64().isBlank())
            x.append("<patientSignatureBase64>").append(esc(p.patientSignatureBase64().trim())).append("</patientSignatureBase64>");
        if (physicianAllowed && p.countersignatureBase64() != null && !p.countersignatureBase64().isBlank())
            x.append("<physicianSignatureBase64>").append(esc(p.countersignatureBase64().trim())).append("</physicianSignatureBase64>");
        x.append("</consent></cm2:addConsent></soapenv:Body></soapenv:Envelope>");
        return x.toString();
    }

    private static void key(StringBuilder x, String[] k) {
        x.append("<domainName>").append(esc(k[0])).append("</domainName><name>").append(esc(k[1])).append("</name><version>")
                .append(esc(k[2])).append("</version>");
    }

    private static String[] split(String key, String what) throws DeliveryException {
        String[] parts = key == null ? new String[0] : key.split(";", -1);
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw new DeliveryException("The key of " + what + " is not in the form domain;name;version", false);
        }
        return new String[]{parts[0].trim(), parts[1].trim(), parts[2].trim()};
    }

    static String faultOf(String body) {
        if (body == null) return null;
        Matcher m = FAULT.matcher(body);
        if (m.find()) return shorten(unesc(m.group(1)));
        return body.contains(":Fault>") || body.contains("<Fault>") ? "SOAP fault without a message" : null;
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&apos;");
                default -> { if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') b.append(c); }
            }
        }
        return b.toString();
    }

    private static String unesc(String s) { return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&"); }

    @Override
    public String ping() throws DeliveryException {
        HttpResponse<String> res = send(request(baseUrl + s.servicePath() + "?wsdl").header("Accept", "text/xml").GET().build());
        if (res.statusCode() != 200) throw new DeliveryException("GET " + s.servicePath() + "?wsdl answered " + res.statusCode(), retryable(res.statusCode()));
        if (!res.body().contains("definitions")) throw new DeliveryException("The address answers, but not with a gICS service description (WSDL)", false);
        return "gICS erreichbar (Dienstbeschreibung gefunden)";
    }
}
