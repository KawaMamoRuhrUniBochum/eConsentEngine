# MII eConsent Engine

[![Interactive Walkthrough](https://img.shields.io/badge/Interactive_Walkthrough-Open_Demo-blue?style=for-the-badge)](https://kawamamoruhrinibochum.github.io/eConsentEngine/mii_econsent_engine_step_by_step_walkthrough.html)

A Java service with a React tablet app that captures patient consent from **gICS exchange-format templates**,
builds validated **HL7 FHIR R4 `Consent`** resources that conform to the MII profiles, collects the signatures of the
patient **and** of the person who explained the consent, and produces a **PDF/A with an electronic seal and a SHA-256 hash**
as proof of what was signed.

> **Status:** working prototype. Data is kept **in memory** (lost on restart), there is **no staff login** yet, and
> **delivery to a FHIR server** is not built. See [Known limits](#known-limits).

---

## Contents

1. [What it does](#what-it-does)
2. [Requirements](#requirements)
3. [Quick start](#quick-start)
4. [Using the system](#using-the-system)
5. [Configuration](#configuration)
6. [Electronic seal and PDF](#electronic-seal-and-pdf)
7. [Administration: form versions and policy validity](#administration-form-versions-and-policy-validity)
8. [REST API](#rest-api)
9. [Status model](#status-model)
10. [Security notes](#security-notes)
11. [Tests](#tests)
12. [Project layout](#project-layout)
13. [Troubleshooting](#troubleshooting)
14. [Known limits](#known-limits)

---

## What it does

```
 Staff                         Patient (tablet)                 Staff (informing person)
 ─────                         ────────────────                 ────────────────────────
 start session for a patient → read text, answer Ja/Nein,    →  countersign: name, function,
 (form version + patient ref)  check answers, sign               signature
                                      │                                │
                                      ▼                                ▼
                         Consent built + validated (FHIR R4)    state = COMPLETE
                         stored as READY, "awaiting                     │
                         countersignature"                              ▼
                                                           PDF/A created, sealed, SHA-256 stored
```

* **Form versions.** A gICS template plus an MII profile are uploaded and checked (two dry runs); only a version that
  passes becomes `ACTIVE`. Versions are immutable.
* **Sessions.** Staff start a time-limited session (default 60 minutes) for a patient. The patient reference comes from staff,
  never from the tablet.
* **Patient flow (tablet).** Welcome, questions (mandatory ones must be answered "Ja"), review, name and signature.
  Answers are kept in the browser against accidental reloads. A lost connection is safe to retry (idempotency key).
* **Consent.** Built with HAPI FHIR, validated against the MII profile, stored as `READY`
  (or `FAILED_VALIDATION` / `FAILED_BUILD`, never discarded).
* **Countersignature.** The person who explained the consent signs with name, function and signature, right after the
  patient or later from any device.
* **Staff pages.** Consent list with filters and search, detail page with the signed text and both signatures,
  open sessions with cancel, PDF check, settings.
* **PDF.** When both have signed, one PDF/A-2b is created (text, answers, both signatures, times), sealed
  (PAdES) if a certificate is configured, and its SHA-256 is stored. Any PDF can later be checked against the stored hash.

## Requirements

| Tool | Version | Notes |
| :--- | :--- | :--- |
| JDK | **19 or newer** | `java -version`; the project is compiled for Java 19. |
| Maven | 3.9+ | Needs access to Maven Central (HAPI FHIR, Spring Boot, PDFBox, DSS). |
| Node.js | **22 LTS** (20.19+ works) | Only for the tablet app. `node -v` |
| Browser | current Chrome, Edge, Firefox or Safari | Tablet: iPad Safari or Android Chrome, touch or pen. |
| Memory | about 1 GB free for the backend | HAPI FHIR validation is memory hungry on first use. |

The first start takes a while: the bundled templates are checked with the FHIR validator before they become available.

## Quick start

All commands are for PowerShell (Windows); on Linux/macOS they are the same except for the environment variable syntax.

### 1. Backend

```powershell
cd MII_eConsent_Engine
mvn clean test          # optional but recommended, about 1 minute
mvn spring-boot:run     # or start org.example.app.web.EConsentApplication in IntelliJ
```

Wait for the log lines `Form version ... registered after dry run`, then check:

* `http://localhost:8080/form-versions` returns two `ACTIVE` versions (MII Broad Consent 1.7.b with PROM module, and 1.6.d).
* `http://localhost:8080/swagger-ui.html` shows the API (for developers; see [Security notes](#security-notes)).

The server listens on **127.0.0.1:8080** only.

### 2. Tablet / staff app

```powershell
cd frontend
npm install
npm run dev             # http://localhost:5173
```

Open **http://localhost:5173** (exactly this address, the backend's CORS rule allows only this origin).
To use another backend address create `frontend/.env.local` with `VITE_API_BASE=http://localhost:8080`.

No backend at hand? `npm run mock` starts a stand-in API on port 8080 for trying out the screens.

### 3. First consent in ten steps

1. Open `http://localhost:5173` and go to **Einstellungen**: enter your name and function, **Speichern**.
2. **Neue Einwilligung**: choose the form version, enter a patient reference (e.g. `Patient/123456`),
   the patient's name, an organisation reference (e.g. `Organization/hospital-1`) and the institution name.
3. **Sitzung starten**, then **Auf diesem Tablet öffnen** (or copy the link for another tablet).
4. Patient: **Beginnen**, answer every question, **Weiter**, check, **Weiter zur Unterschrift**, enter name, sign, **Einwilligung abgeben**.
5. The tablet says "Bitte geben Sie das Gerät jetzt an das Personal zurück".
6. Staff: **Nur für Personal: Gegenzeichnung**, check name and function, sign, **Gegenzeichnen**.
7. **Einwilligungen**: the consent shows as **Vollständig**. Open it.
8. **PDF herunterladen**. Note the SHA-256 on the page.
9. **PDF prüfen**: upload the downloaded file. Result: **Original**. Change the file in any way and upload again: **Nicht als Original erkannt**.
10. **FHIR-Ressource anzeigen** shows the generated `Consent`.

## Using the system

### Staff menu

| Menu | What it is for |
| :--- | :--- |
| **Neue Einwilligung** | Start a session for a patient and hand the tablet over. |
| **Einwilligungen** | All consents, newest first. Filter: waiting for countersignature, complete, error. Search by name, patient reference or number. The badge counts consents waiting for the countersignature. Refreshes every 30 seconds. |
| **Offene Sitzungen** | Sessions that were started but not submitted: open again on this tablet, copy the link, cancel. |
| **Administration** | Upload templates and profiles, enter the validity period of every policy, activate, retire or copy form versions, maintain the policy validity catalog (see [Administration](#administration-form-versions-and-policy-validity)). |
| **PDF prüfen** | Upload a PDF and see whether these exact bytes were created by this system. |
| **Einstellungen** | Name and function of the person working on this device (prefilled in the countersignature). Stored only in this browser. |

The patient page (`#/s/<sessionId>`) has no menu.

### Typical hospital workflow

1. The nurse or study staff starts a session and hands over the tablet.
2. The patient answers and signs, the tablet is handed back.
3. The doctor or informing person countersigns immediately on the same tablet **or later**
   (**Einwilligungen**, filter "Wartet auf Gegenzeichnung").
4. The PDF is created automatically when the countersignature is saved. Print it or hand it out from the detail page.

### States of a consent

| State | Meaning |
| :--- | :--- |
| **Wartet auf Gegenzeichnung** | The patient signed, the informing person has not. No PDF yet. Must not be delivered. |
| **Vollständig** | Both signed. A PDF exists (or is created on first request). |
| **Fehler – Prüfung nötig** | The patient's submission was saved, but the FHIR Consent could not be built or validated. It cannot be countersigned. Look at the messages on the detail page and in the server log. |

## Configuration

Backend settings are in `src/main/resources/application.yml`. Every setting can also be given as an environment variable
or a command line argument (`--econsent.session-ttl-minutes=30`).

| Setting | Default | Meaning |
| :--- | :--- | :--- |
| `server.address` | `127.0.0.1` | Bind address. **Keep it** until a login exists. |
| `server.port` | `8080` | HTTP port. If you change it, set `VITE_API_BASE` in the frontend too. |
| `spring.servlet.multipart.max-file-size` | `10MB` | Upload limit for templates, profiles and PDFs to check. |
| `econsent.session-ttl-minutes` | `60` | How long a started session stays valid. |
| `econsent.bootstrap.enabled` | `true` | Registers the two bundled templates at start (the store is empty after every restart). Set `false` to start with no form versions and upload your own. |
| `econsent.catalog.seed-defaults` | `true` | Fills an empty validity catalog from the bundled `policy-validity-rules.json` at start. |
| `econsent.seal.keystore` | empty | PKCS#12 file with the institution's certificate. Empty means: PDFs are **not sealed**. |
| `econsent.seal.password` | empty | Keystore password. Use `${SEAL_PASSWORD}` and an environment variable. |
| `econsent.seal.alias` | first key | Which key in the keystore to use. |
| `econsent.seal.tsa-url` | empty | RFC 3161 time stamp server. With it the seal becomes PAdES-B-T and proves the time. |

Frontend settings:

| Setting | Where | Meaning |
| :--- | :--- | :--- |
| `VITE_API_BASE` | `frontend/.env.local` | Backend address, default `http://localhost:8080`. |
| port 5173 | `frontend/vite.config.js` | Fixed, because `CorsConfig` allows only `http://localhost:5173`. To use another origin change `CorsConfig` as well. |

## Electronic seal and PDF

Without a certificate the system creates the PDF and its hash but **does not seal it**; the detail page says
"Ohne elektronisches Siegel". To seal:

1. Create a PKCS#12 keystore. For a test (self-signed, readers will show it as not trusted):

   ```powershell
   keytool -genkeypair -alias seal -keyalg RSA -keysize 3072 -validity 365 -storetype PKCS12 `
     -keystore C:\econsent\seal.p12 -dname "CN=eConsent Test Seal, O=Klinik Testhausen, C=DE"
   ```

   For real use, get an organisational seal certificate (PAdES-capable) from a trust service provider as a `.p12` file.
   Keep the file and its password **out of git**.

2. Configure it:

   ```yaml
   econsent:
     seal:
       keystore: C:/econsent/seal.p12     # forward slashes
       password: ${SEAL_PASSWORD}
       # alias: seal
       # tsa-url: https://your-time-stamp-server/
   ```

3. Start the backend with the password in the environment:

   ```powershell
   $env:SEAL_PASSWORD = "the-password"
   mvn spring-boot:run
   ```

4. Complete a **new** consent. A PDF is created once per consent and never replaced, so existing PDFs stay unsealed.
   The detail page now shows "Mit elektronischem Siegel", and Adobe Reader shows a signature panel.

A wrong path or password stops the start-up with a clear error; it never silently produces unsealed PDFs.

What the hash and seal prove: *this institution created exactly this document at this time, and it has not changed since.*
They do not prove the patient's identity; record how identity was checked. Details and the checks to do once
(veraPDF, Adobe Reader) are in [`docs/pdf-and-seal.md`](docs/pdf-and-seal.md).

## Administration: form versions and policy validity

A form version is a gICS exchange-format template (JSON), an MII `StructureDefinition` profile (JSON) and the **validity period of every policy** the template uses.
The validity is entered by the admin, not read from a fixed file, because it changes over time. Menu **Administration**.

### Uploading a new form (draft, validity, activation)

1. **Upload** template and profile (Administration, "Neues Formular hochladen"). The system stores a **draft** and lists every policy of the template
   (the policy codes, i.e. the OIDs, with the modules that use them). A policy that is in the catalog gets its period from there ("aus Katalog");
   a policy that is **not** in the catalog is marked **"fehlt"** (red).
2. **Enter the validity** (years, and whether the end day is included) for every policy that is missing. Catalog values can be changed for this form.
   A draft is never offered to a tablet.
3. **Prüfen und aktivieren.** Activation is only possible when every policy has a period. The engine then builds test consents with exactly these periods
   (two dry runs: all answers "Ja", and only the mandatory ones "Ja") and validates them against the uploaded profile.
   On any problem the draft stays a draft and the problems are listed. Optional: retire the other active versions of the same template, and remember newly entered
   values in the catalog.
4. A **preview** shows the form as the tablet would show it.

### Rules

* Validity of an active version is **frozen**. Changing the catalog later never changes an existing version or an existing consent.
  To change a period, use **"Neue Version daraus"** (copy to a new draft), change the value, activate, and retire the old version.
* **Retire / reactivate:** a retired version is no longer offered for new sessions; sessions and consents already made keep working.
* **Drafts** can be deleted. Active and retired versions are never deleted, consents refer to them.
* Uploading the same files again shows a warning that they already exist as a version.
* Versions made before this feature (none, unless you kept data) use the engine's built-in default rules.

### Policy validity catalog (Administration, "Gültigkeiten")

The catalog holds the default period per policy code. At the first start it is filled from `src/main/resources/policy-validity-rules.json`
(`econsent.catalog.seed-defaults=false` disables this). After that the admin maintains it: add, change, delete, **export** and **import**
(same JSON format as the file; import checks the whole file first and can replace the catalog). The catalog is in memory like the other data.

### Bundled forms and the one-step upload

* The MII Broad Consent templates 1.7.b (with PROM module) and 1.6.d are registered at start (`econsent.bootstrap.enabled`), using the catalog.
* `POST /form-versions` (multipart: `template`, `profile`, optional `templateKey`) uploads and activates in one step. It is refused with `422`
  (stage `validity`) when a policy is not in the catalog; use the draft flow then. Request examples: [`docs/requests.http`](docs/requests.http).
* Profile files for other MII versions (1.0.8, 1.0.9, 1.1.0) are in `src/main/resources`.

## REST API

Interactive documentation: `http://localhost:8080/swagger-ui.html`. Errors are RFC 9457 problem responses
(`404` not found, `409` conflict, `410` session expired, `400` bad input, `422` not acceptable with a `problems` list).

| Method | Path | Purpose |
| :--- | :--- | :--- |
| `GET` | `/form-versions` | Active form versions. |
| `POST` | `/form-versions` | Upload and check template + profile (multipart). |
| `POST` | `/form-versions/{id}/retire` | Retire a version. |
| `GET` | `/admin/form-versions` | All versions (draft, active, retired) with policies and validity. |
| `POST` | `/admin/form-drafts` | Upload template + profile as a draft (multipart). Lists policies, marks missing validity. |
| `PUT` | `/admin/form-versions/{id}/validity` | Enter validity (`rules`: code, durationYears, inclusiveEndDay) on a draft. |
| `POST` | `/admin/form-versions/{id}/activate` | Check with the engine and activate (`retireOthers`, `rememberInCatalog`). `422` while a validity is missing. |
| `POST` | `/admin/form-versions/{id}/copy` | New draft from an existing version, to change its validity. |
| `POST` | `/admin/form-versions/{id}/retire`, `/reactivate` | Take out of use / back into use. |
| `DELETE` | `/admin/form-versions/{id}` | Delete a draft. |
| `GET` | `/admin/form-versions/{id}/preview` | The form as the tablet shows it. |
| `GET`, `PUT`, `DELETE` | `/admin/policy-validity` | Catalog of validity per policy code (`DELETE ?code=`). |
| `GET`, `POST` | `/admin/policy-validity/export`, `/import` | Rules file in the format of `policy-validity-rules.json`. |
| `POST` | `/sessions` | Staff start a session (`formVersionId`, `patientRef`, `organizationRef`, `patientName`, `institutionName`). |
| `GET` | `/sessions` | All sessions, newest first, with state `OPEN`, `EXPIRED`, `SUBMITTED`, `CANCELLED`. |
| `GET` | `/sessions/{id}/form` | The form for the tablet (text blocks and questions, institution filled in). |
| `POST` | `/sessions/{id}/submission` | The patient's answers and signature with an idempotency key. `201`, or `200` for a replay, or `422` with every problem. |
| `POST` | `/sessions/{id}/cancel` | Cancel a session that was not submitted. |
| `GET` | `/consents?state=&q=&limit=` | Consent list (state: `AWAITING_COUNTERSIGNATURE`, `COMPLETE`, `NEEDS_ATTENTION`). |
| `GET` | `/consents/{id}` | Status of one consent. |
| `GET` | `/consents/{id}/document` | Signed text and both signatures (for the detail page). |
| `POST` | `/consents/{id}/countersignature` | The informing person signs (name, function, signature, time, idempotency key). |
| `GET` | `/consents/{id}/fhir` | The FHIR R4 `Consent`. |
| `GET` | `/consents/{id}/pdf` | The PDF of a complete consent (same bytes every time). |
| `GET` | `/consents/{id}/pdf/info` | PDF hash, seal status, size. |
| `POST` | `/documents/verify` | Upload a PDF (multipart `file`): `known: true` only for exactly the stored bytes. |

Submissions and countersignatures are **idempotent**: sending the same request again (same key) after a lost response
returns the stored result and creates nothing twice. A different key for an already signed consent is a `409`.

## Status model

```
Consent status     READY | FAILED_VALIDATION | FAILED_BUILD          (result of building the FHIR Consent)
Workflow state     READY + no countersignature  -> AWAITING_COUNTERSIGNATURE
                   READY + countersignature     -> COMPLETE            (PDF created)
                   anything else                -> NEEDS_ATTENTION
Session state      OPEN | EXPIRED | SUBMITTED | CANCELLED
```

## Security notes

* **No login yet.** Anyone who can reach the web pages can read the consent list with patient names and
  can start sessions. The backend therefore listens on `127.0.0.1` only. **Do not expose it to a network** (no port
  forwarding, no `server.address: 0.0.0.0`) until staff authentication and per-role access exist.
* The patient page has a link to the countersignature page for the handover; without a login it is not a security boundary.
* Swagger UI and `/v3/api-docs` are on. For production set `springdoc.swagger-ui.enabled=false` and `springdoc.api-docs.enabled=false`.
* The sealing password belongs in an environment variable or a secret store, never in the repository.
* Template HTML is sanitised before it is shown on the tablet (no scripts, links, forms, images). The PDF takes only text
  from the template.
* The tablet never sends patient or organisation identity; they come from the staff-created session.
* Data lives in memory. Patient data on disk, backups, retention and audit logging need the database step.

## Tests

```powershell
mvn clean test                  # backend, about 200 tests, 1 minute
cd frontend
npm test                        # frontend logic: answers, API client, storage, signature geometry, routes, staff helpers
```

Highlights: `FormToConsentIntegrationTest` (template to validated FHIR across profile versions, including narrative equals form text),
`SubmissionMapperTest` (all rejection codes), `SessionServiceTest`, `ConsentServiceTest` (countersignature, list, races),
`ConsentPdfServiceTest` (hash, write-once, verify, readable names), `AdminDraftFlowTest` (draft, missing validity, activation, copy, catalog), `TemplatePolicyScannerTest`, `PdfLayoutTest`, `PdfBoxConsentRendererTest` and `DssPdfSealerTest`
(real PDF and real seal with a throw-away certificate).

The screens are not covered by `npm test`; they were driven in Chromium against `frontend/mock/server.mjs`.

## Project layout

```text
MII_eConsent_Engine
├── pom.xml
├── docs/                         requests.http (IntelliJ HTTP client), pdf-and-seal.md
├── frontend/                     React tablet and staff app (Vite), mock API in frontend/mock
│   └── src/                      PatientFlow, StaffStart, ConsentList, ConsentDetail, Countersign,
│                                 SessionList, VerifyPdf, Settings, api.js, storage.js, staff.js ...
└── src/main
    ├── java/org/example
    │   ├── consent/              engine: loader, populator (FHIR Consent), form, submission mapper
    │   ├── validation/           HAPI FHIR validator, snapshot generation
    │   ├── structureDefinition/  profile version detection
    │   ├── tools/                loading profiles, code systems, value sets
    │   └── app/                  the application
    │       ├── domain/           FormVersion, ConsentSession, StoredConsent, Countersignature, ConsentPdf
    │       ├── store/            in-memory stores (swap for a database here)
    │       ├── service/          FormUpload, FormVersion, Session, Consent, ConsentPdf services
    │       ├── pdf/              layout (pure), PDFBox renderer (PDF/A), seal (DSS, PAdES)
    │       └── web/              controllers, DTOs, error handler, CORS, wiring (AppConfig), bootstrap
    └── resources/                application.yml, bundled templates and profiles, code systems, fonts (DejaVu)
```

The engine under `consent/` can also be used as a library; see `FormToConsentIntegrationTest` for the call sequence.

## Troubleshooting

| Symptom | Cause and fix |
| :--- | :--- |
| `release version 19 not supported` / wrong Java | Run `java -version` and `mvn -v`; set `JAVA_HOME` to JDK 19+. |
| Start-up is slow, first call is slow | HAPI FHIR loads and snapshots the profiles once. Wait for the "registered after dry run" log lines. |
| `GET /form-versions` returns `[]` | Bootstrap failed (see the log for the problem) or `econsent.bootstrap.enabled=false`. Upload a template. |
| Browser shows "Server nicht erreichbar" / CORS error | Backend not running on 8080, or the app is not opened on exactly `http://localhost:5173`. |
| Port 5173 already in use | Stop the other Vite process. The port is fixed on purpose (CORS). |
| `422` when uploading a template | The `problems` list says which dry run failed and why (stage and message). Nothing was stored. |
| `409 Session was cancelled` / `410` | The session was cancelled or expired. Start a new one. |
| Consent is **Fehler – Prüfung nötig** | The FHIR Consent failed validation or building; the patient's signature is still stored. See the messages on the detail page and the server log. |
| PDF panel says "PDF konnte nicht erstellt werden" | The signatures are safe. See the server log (`PDF for consent ... could not be created`), fix the cause (often the seal keystore), press "Erneut versuchen". |
| App does not start after configuring the seal | `econsent.seal.keystore does not exist`: wrong path. Wrong password or alias: error from the keystore. |
| "Ohne elektronisches Siegel" although configured | The PDF was created before the configuration. Existing PDFs are never replaced; make a new consent. |
| Adobe says the signature identity is unknown | Normal for a self-signed test certificate. Use a certificate from a trust service provider. |
| `NoClassDefFound javax/xml/bind` or `No implementation found for IUtils` in tests | The pom pins the JAXB 2.3 libraries and `dss-utils-apache-commons` for DSS 5.13. Keep those dependencies. |
| Data gone after restart | By design for now (in-memory stores). |

## Known limits

* In-memory storage only; PostgreSQL (with Flyway) is the next storage step.
* No staff login, roles or audit log. This includes the **Administration** pages: anybody who can reach the server can change form versions and validity. Keep the server on `127.0.0.1` until a login exists.
* No delivery to a target FHIR server and no gICS mapping yet. The signatures and the PDF are stored with the consent but are not yet
  part of the FHIR `Consent`; a separate resource (for example `Provenance` or `DocumentReference` carrying the PDF hash) is planned for delivery.
  Only `COMPLETE` consents should be delivered.
* Patient resolution and a gICS pre-check (is there already a consent?) are not built; the patient reference is entered by staff.
* Revocation (Widerruf), legal representatives, interpreters and minors are not modelled.
* Two site-specific placeholders of the MII text (biobank details) are still blank.
* The legal level of the signature is a *simple* electronic signature on a tablet plus an institutional seal. Whether this is
  enough for your study must be confirmed with your data protection officer and ethics committee.
* German user interface only.