# PDF of a complete consent, hash and electronic seal

When the patient **and** the informing person have signed, the server creates **one PDF** for the consent:
text of the consent, the patient's answers (question and Ja/Nein), both signature images with name, function and time,
and a footer with the consent number and the hash of the consent text. The PDF is created once and never replaced.

```
patient signs ─▶ informing person signs ─▶ PDF is rendered (PDF/A-2b) ─▶ sealed (PAdES) ─▶ SHA-256 of the final bytes stored
```

* `GET /consents/{id}/pdf` – the PDF (always the same bytes). `GET /consents/{id}/pdf/info` – hash, seal status, size.
* `POST /documents/verify` (multipart, field `file`) – `known: true` only if exactly these bytes were created by this system.
* If the PDF cannot be created, the countersignature is still saved; the next request for the PDF tries again.
* Page layout is in `PdfLayout` (tested without a PDF library); `PdfBoxConsentRenderer` only draws.
  Fonts: DejaVu Sans (embedded, license in `src/main/resources/fonts`).

## Electronic seal

Without a certificate the PDF is created **unsealed** (the info says so). To seal, add to `application.yml` (or environment):

```yaml
econsent:
  seal:
    keystore: C:/econsent/seal.p12
    password: ${SEAL_PASSWORD}      # keep it out of the file
    alias:                           # optional
    tsa-url:                         # optional, RFC 3161 time stamp server -> PAdES-B-T
```

The certificate should be an institutional seal certificate (qualified or advanced, from a trust service provider).
For a first test, a self-signed one works, but readers will show it as not trusted:

```bash
keytool -genkeypair -alias seal -keyalg RSA -keysize 3072 -validity 365 -storetype PKCS12 \
        -keystore seal.p12 -dname "CN=eConsent Test Seal, O=Klinik Testhausen, C=DE"
```

## What is verified, and what you should check once

Verified automatically (no PDF library needed): layout, text extraction from the consent HTML, answers, hash,
write-once storage, verify logic, the endpoints' types, the React pages in a browser against a mock.

**Not run by the author** (needs PDFBox, DSS and BouncyCastle; run `mvn test` and look at the PDF):

1. `PdfBoxConsentRendererTest`, `DssPdfSealerTest` – render, read back, seal, check the signature dictionary.
2. Open one real PDF: do text, umlauts and both signatures look right?
3. Check PDF/A conformance of an *unsealed* and a *sealed* sample with [veraPDF](https://verapdf.org/) (target: PDF/A-2b).
4. Open a sealed PDF in Adobe Reader: is the seal shown, and does it turn invalid after you change one byte?
5. Dependency versions (DSS 5.13, PDFBox 2.0.31) were chosen from memory; if Maven cannot resolve DSS from Maven Central,
   add the EU repository from the DSS documentation.

## Legal note

A signature drawn on a tablet is a *simple* electronic signature. The seal and hash prove *this institution created
exactly this document at this time and it has not changed since*. They do not prove the patient's identity: record how
identity was checked. Whether this is enough for your study must be confirmed with the data protection officer and ethics committee.
