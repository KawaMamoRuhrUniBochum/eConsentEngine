package org.example.app.delivery;

import java.time.Instant;
import java.util.Map;

/**
 * Everything a target needs about one complete consent. answers: module key ("domain;name;version") to true for "Ja".
 * Signatures are base64 images (as captured), the PDF is the final (sealed) file.
 */
public record DeliveryPayload(String consentId, String templateKey, String patientRef, String patientName, String institutionName,
                              String consentJson, Instant signedAt, Map<String, Boolean> answers,
                              String patientSignatureBase64, String patientSignerName,
                              String countersignerName, String countersignerFunction, Instant countersignedAt,
                              String countersignatureBase64, byte[] pdf, String pdfSha256, boolean pdfSealed) { }
