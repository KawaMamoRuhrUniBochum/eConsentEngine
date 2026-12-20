package org.example.app.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * Sends the FHIR R4 Consent to a FHIR server with PUT [base]/Consent/[consent id], so sending it again replaces the same resource
 * instead of creating a second one. Optionally also a DocumentReference (PUT [base]/DocumentReference/[consent id]-pdf) that carries
 * the PDF with both signatures and its SHA-256, linked to the Consent.
 *
 * The server must accept client-assigned ids and must know the patient the Consent refers to (or not enforce references).
 */
public final class FhirServerTarget extends HttpTargetSupport {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String FHIR_JSON = "application/fhir+json";
    static final String PDF_HASH_SYSTEM = "urn:econsent:pdf-sha256";

    private final boolean sendPdf;

    public FhirServerTarget(String baseUrl, HttpClient client, HttpAuth auth, Duration timeout, boolean sendPdf) {
        super(baseUrl, client, auth, timeout);
        this.sendPdf = sendPdf;
    }

    @Override public String name() { return "fhir"; }

    @Override public String describe() { return "FHIR-Server " + baseUrl + (sendPdf ? " (Consent und PDF)" : " (nur Consent)"); }

    @Override
    public String deliver(DeliveryPayload p) throws DeliveryException {
        ObjectNode consent = consentWithId(p);
        put("Consent", p.consentId(), consent);
        if (sendPdf) put("DocumentReference", p.consentId() + "-pdf", documentReference(p, consent));
        if (p.revokesConsentId() != null && p.revokedConsentJson() != null) {
            // Widerruf: the new Consent carries all answers that are valid now, so the old one is no longer in force.
            put("Consent", p.revokesConsentId(), withdrawn(p));
        }
        return "Consent/" + p.consentId();
    }

    /** The consent that was withdrawn, sent again with status inactive. */
    ObjectNode withdrawn(DeliveryPayload p) throws DeliveryException {
        try {
            JsonNode node = JSON.readTree(p.revokedConsentJson());
            if (node == null || !node.isObject() || !"Consent".equals(node.path("resourceType").asText())) {
                throw new DeliveryException("The withdrawn consent is not a FHIR Consent", false);
            }
            ObjectNode o = (ObjectNode) node;
            o.put("id", p.revokesConsentId());
            o.put("status", "inactive");
            return o;
        } catch (IOException e) {
            throw new DeliveryException("The withdrawn consent cannot be read: " + e.getMessage(), false, e);
        }
    }

    ObjectNode consentWithId(DeliveryPayload p) throws DeliveryException {
        try {
            JsonNode node = JSON.readTree(p.consentJson());
            if (node == null || !node.isObject() || !"Consent".equals(node.path("resourceType").asText())) {
                throw new DeliveryException("The stored consent is not a FHIR Consent", false);
            }
            ObjectNode o = (ObjectNode) node;
            o.put("id", p.consentId());
            return o;
        } catch (IOException e) {
            throw new DeliveryException("The stored consent cannot be read: " + e.getMessage(), false, e);
        }
    }

    ObjectNode documentReference(DeliveryPayload p, ObjectNode consent) {
        ObjectNode d = JSON.createObjectNode();
        d.put("resourceType", "DocumentReference");
        d.put("id", p.consentId() + "-pdf");
        d.put("status", "current");
        d.put("docStatus", "final");
        d.putObject("type").put("text", "Einwilligungserklärung (PDF mit Unterschriften)");
        if (consent.has("patient")) d.set("subject", consent.get("patient").deepCopy());
        if (p.countersignedAt() != null) d.put("date", p.countersignedAt().toString());
        d.put("description", "Einwilligung " + p.consentId() + (p.pdfSealed() ? ", mit elektronischem Siegel" : ", ohne elektronisches Siegel"));
        ArrayNode ids = d.putArray("identifier");
        ids.addObject().put("system", PDF_HASH_SYSTEM).put("value", p.pdfSha256());
        ObjectNode att = d.putArray("content").addObject().putObject("attachment");
        att.put("contentType", "application/pdf");
        att.put("data", Base64.getEncoder().encodeToString(p.pdf()));
        att.put("title", "Einwilligung-" + p.consentId() + ".pdf");
        att.put("size", p.pdf().length);
        d.putObject("context").putArray("related").addObject().put("reference", "Consent/" + p.consentId());
        return d;
    }

    private void put(String type, String id, ObjectNode body) throws DeliveryException {
        String url = baseUrl + "/" + type + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8);
        HttpRequest req = request(url).header("Content-Type", FHIR_JSON).header("Accept", FHIR_JSON)
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        HttpResponse<String> res = send(req);
        int s = res.statusCode();
        if (s < 200 || s >= 300) {
            throw new DeliveryException(type + " was refused with " + s + ": " + shorten(res.body()), retryable(s));
        }
    }

    @Override
    public String ping() throws DeliveryException {
        HttpResponse<String> res = send(request(baseUrl + "/metadata").header("Accept", FHIR_JSON).GET().build());
        if (res.statusCode() != 200) throw new DeliveryException("GET /metadata answered " + res.statusCode(), retryable(res.statusCode()));
        try {
            JsonNode n = JSON.readTree(res.body());
            if (!"CapabilityStatement".equals(n.path("resourceType").asText())) throw new DeliveryException("The address answers, but not like a FHIR server (no CapabilityStatement)", false);
            return "FHIR-Server erreichbar (FHIR " + n.path("fhirVersion").asText("?") + ")";
        } catch (IOException e) {
            throw new DeliveryException("The address answers, but not with JSON: " + shorten(res.body()), false, e);
        }
    }
}
