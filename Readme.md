# MII eConsent Engine

[![Interactive Walkthrough](https://img.shields.io/badge/Interactive_Walkthrough-Open_Demo-blue?style=for-the-badge)](https://kawamamoruhrinibochum.github.io/eConsentEngine/mii_econsent_engine_step_by_step_walkthrough.html)

**A Java service and library bridging gICS consent templates, session-managed tablet capture APIs, and validated HL7 FHIR R4 `Consent` resources for the German Medical Informatics Initiative (MII).**

## Introduction & Problem Statement

In German university hospitals participating in the **Medical Informatics Initiative (MII)**, patient broad consent is authored and managed in **gICS** (Generic Informed Consent Service), presented digitally to patients on clinical tablets via REST APIs, and exchanged across data integration centers (DIZ) as **HL7 FHIR R4 `Consent`** resources conforming to strict MII StructureDefinitions (`mii-pr-consent-einwilligung`).

Translating a gICS export into a profile-conformant FHIR resource involves non-trivial challenges:

* **Version Drift Across Profiles:** MII profile versions (e.g., `v1.0.8` vs. `v2026.0.0` / `v1.1.0`) pin different terminology systems, base profiles (`HL7 Consent` vs. `ConsentManagementConsent`), and slicing discriminators.

* **Separation of Concerns & Session Security:** Clinical tablets should remain thin presentation clients—free of FHIR rules, composite policy keys, or template placeholder parsing—while session-scoped endpoints bind trusted patient and organization identities on the server.

* **Zero-Trust Atomic Validation:** Patient and organization identifiers must never be trusted from the client payload, omitted questions must never silently default to `deny`, and every validation violation must be surfaced atomically as an RFC 7807 `ProblemDetail` (`HTTP 422`).

The **MII eConsent Engine** solves this by separating consent processing into **FormVersion Management**, **Session-Scoped Form Rendering**, **Zero-Trust Submission Mapping**, and **Profile-Aware FHIR Population, Validation & Persistence**.

## High-Level Architecture

```mermaid
flowchart LR
    subgraph Inputs ["1. Configuration & Definitions"]
        EXCHANGE["gICS Exchange JSON<br/>(Domain, Policies, Modules, Template)"]
        PROF["MII FHIR Profile<br/>(StructureDefinition Differential)"]
    end

    subgraph Core ["2. MII eConsent Engine & REST API"]
        LOAD["ConsentTemplateLoader<br/>& FormVersion Service"]
        CFG["ConfigurationExtractor<br/>& SnapshotGenerator"]
        SESS["Session Service<br/>(POST /sessions)"]
        FORM["FormDefinitionBuilder<br/>(GET /sessions/{id}/form)"]
        MAP["SubmissionMapper<br/>(POST /sessions/{id}/submission)"]
        POP["ConsentPopulator<br/>& ProvisionBuilder"]
        VAL["FhirValidatorService<br/>& Consent Store"]
    end

    subgraph Runtime ["3. Clinical Runtime & Output"]
        TAB["Tablet / Swagger Client<br/>(FormDefinition -> TabletSubmission)"]
        FHIR["Validated HL7 FHIR R4 Consent<br/>(GET /consents/{id})"]
    end

    EXCHANGE --> LOAD
    PROF --> CFG
    LOAD --> CFG
    LOAD --> SESS
    SESS --> FORM
    CFG --> FORM
    FORM -- "FormDefinition (HTML)" --> TAB
    TAB -- "TabletSubmission (YES/NO + Sig)" --> MAP
    SESS -- "SessionContext" --> MAP
    MAP -- "ConsentRequest" --> POP
    CFG --> POP
    POP --> VAL
    VAL --> FHIR
```

## REST API & Swagger Endpoints

The service exposes OpenAPI / Swagger UI endpoints to drive the complete consent capture lifecycle:

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/form-versions` | Lists active loaded gICS consent templates (`id`, `templateKey`, `status`, `createdAt`). |
| `POST` | `/sessions` | Starts a time-bounded capture session (`sessionId`, `formVersionId`, `expiresAt`) bound to trusted patient and organization context. |
| `GET` | `/sessions/{sessionId}/form` | Renders the ordered `FormDefinition` (`INFO` and `QUESTION` HTML blocks with resolved placeholders) for the session. |
| `POST` | `/sessions/{sessionId}/submission` | Validates `TabletSubmission` atomically (`422` RFC 7807 `ProblemDetail` on errors) or maps, populates, validates, and persists the FHIR `Consent` (`{ consentId, status: "READY", replay }`). |
| `GET` | `/consents/{consentId}` | Retrieves the generated, profile-conformant HL7 FHIR R4 `Consent` resource. |

## Key Capabilities

* **Profile-Adaptive Configuration:** Dynamically inspects the target `StructureDefinition` differential and expands full snapshots on top of base profiles, automatically resolving LOINC and MII category slices across profile releases without hard-coded overrides.

* **Thin-Client Tablet Form Contract (`FormDefinition`):** Sorts modules by `orderNumber`, classifies informational headers (`INFO`) vs. actionable questions (`QUESTION`) structurally (by assigned policies rather than fragile module names), resolves institution placeholders, and emits clean, pre-rendered HTML blocks.

* **Atomic, Zero-Trust Submission Validation (`SubmissionMapper`):** Merges untrusted tablet answers (`YES` / `NO`) and Base64 signatures with backend-owned `SessionContext` identities, enforcing completeness, mandatory consent rules, signature integrity, and clock-skew bounds (`±5 min`), returning all violations in a single `HTTP 422` `ProblemDetail` payload.

* **Idempotent Persistence & Policy-Specific Periods:** Deduplicates retries via `idempotencyKey` (`replay: true/false`), stores `READY` consent records for retrieval via `GET /consents/{consentId}`, and calculates policy-specific ISO-8601 validity windows (e.g., 5 years for collection/transfer policies and 30 years for processing/storage).

* **XHTML-Safe Narrative & Built-in HAPI Validation:** Guarantees valid XHTML inside `Consent.text.div` and verifies generated `Consent` instances against the generated profile snapshot and loaded terminology code systems/value sets.

## End-to-End Sequence Flow

```mermaid
sequenceDiagram
    autonumber
    actor Client as Clinical Staff / Tablet UI
    participant API as REST API (Sessions & Consents)
    participant Engine as ConsentPopulator & Builders
    participant Mapper as SubmissionMapper
    participant Validator as FhirValidatorService

    Client->>API: GET /form-versions
    API-->>Client: Active FormVersions (id, templateKey, status)
    Client->>API: POST /sessions (formVersionId, patientId, orgId)
    API-->>Client: Session (sessionId, formVersionId, expiresAt)
    Client->>API: GET /sessions/{sessionId}/form
    API->>Engine: buildFormDefinition(templateKey, miiProfile, textContext)
    Engine-->>Client: FormDefinition (ordered INFO & QUESTION HTML blocks)

    Note over Client: Patient reviews resolved text,<br/>answers questions, and signs

    Client->>API: POST /sessions/{sessionId}/submission (TabletSubmission)
    API->>Mapper: toRequest(formDefinition, sessionContext, tabletSubmission)

    alt Validation Fails (Missing, Mandatory Declined, Unknown Key, Bad Sig)
        Mapper-->>API: throws SubmissionRejectedException (all SubmissionProblems)
        API-->>Client: HTTP 422 Unprocessable Content (RFC 7807 ProblemDetail)
    else Validation Succeeds
        Mapper-->>API: ConsentRequest (ACCEPTED/DECLINED + decoded SignatureData)
        API->>Engine: populateConsent(consentRequest, miiProfile)
        Engine-->>API: FHIR R4 Consent (Categories, XHTML Narrative, Provisions)
        API->>Validator: validate(consent)
        Validator-->>API: ValidationResult
        API-->>Client: { consentId, status: "READY", replay: false }
        Client->>API: GET /consents/{consentId}
        API-->>Client: Validated HL7 FHIR R4 Consent JSON
    end
```

## Submission Validation Rules (`HTTP 422`)

`SubmissionMapper` evaluates the entire `TabletSubmission` against `FormDefinition` and `SessionContext` in a single pass, returning an RFC 7807 `ProblemDetail` response (`status: 422`) containing every violation:

| Category | Problem Code | Enforcement Rule |
| :--- | :--- | :--- |
| **Trusted Identity** | `PATIENT_MISSING` | `SessionContext.patientId` must be present and non-blank. |
| **Trusted Identity** | `ORGANIZATION_MISSING` | `SessionContext.organizationId` must be present and non-blank. |
| **Form Integrity** | `UNKNOWN_QUESTION` | Every answered `moduleKey` must exist in `FormDefinition`. |
| **Form Integrity** | `ANSWER_FOR_INFO_BLOCK` | Text-only `INFO` blocks cannot receive `YES`/`NO` answers. |
| **Completeness** | `MISSING_ANSWER` | Every `QUESTION` block must be explicitly answered (no silent defaults). |
| **Completeness** | `MANDATORY_DECLINED` | Any block flagged `mandatory = true` must be answered `YES`. |
| **Signature & Time** | `SIGNATURE_MISSING` / `IMAGE_INVALID` | Signature payload, signer name, MIME format, and valid non-empty Base64 bytes are required. |
| **Signature & Time** | `SIGNED_AT_MISSING` / `IN_FUTURE` | `signedAt` timestamp must be present and within `Clock.instant() + 5 minutes`. |

## Project Architecture & Packages

```text
org.example
├── api               # REST Controllers, Session & FormVersion Services, RFC 7807 Exception Handler
├── consent
│   ├── form          # FormDefinition, FormBlock, BlockType, FormDefinitionBuilder
│   ├── loader        # ConsentTemplateLoader (gICS JSON -> ExchangeFormatDefinition)
│   ├── model         # Domain POJOs (ConsentTemplate, ConsentModule, ConsentPolicy)
│   ├── populator     # ConsentPopulator, ConfigurationExtractor, NarrativeBuilder,
│   │                 # ProvisionBuilder, PeriodCalculator, ModuleResolver
│   └── submission    # SubmissionMapper, TabletSubmission, SessionContext,
│                     # SignaturePayload, SubmissionRejectedException
├── tools             # FhirResourceLoader (profiles, CodeSystems, ValueSets)
└── validation        # FhirValidatorService, SnapshotGeneratorService, ValidationSupportFactory
```

## Quick Start

### 1. Run the Service & Explore Swagger UI

```bash
mvn spring-boot:run
```

Open Swagger UI in your browser to test `GET /form-versions`, `POST /sessions`, `GET /sessions/{sessionId}/form`, `POST /sessions/{sessionId}/submission`, and `GET /consents/{consentId}`.

### 2. Programmatic Engine Usage

```java
// 1. Load template and MII profile snapshot
ExchangeFormatDefinition definition = new ConsentTemplateLoader().loadFromClasspath("gics-template.json");
StructureDefinition miiSnapshot = snapshotService.generateSnapshot(miiProfile, miiProfile.getBaseDefinition());

ConsentPopulator populator = new ConsentPopulator(definition);

// 2. Build the rendered form for the tablet
SessionContext session = new SessionContext("Patient/123456", "Organization/hospital-123")
        .institutionName("Example University Hospital");

ConsentRequest textContext = new ConsentRequest();
textContext.setInstitutionName(session.getInstitutionName());

FormDefinition form = populator.buildFormDefinition(templateKey, miiSnapshot, textContext);

// 3. Validate tablet answers and map to a ConsentRequest
SubmissionMapper mapper = new SubmissionMapper();
ConsentRequest request = mapper.toRequest(form, session, tabletSubmission);

// 4. Populate and validate the FHIR R4 Consent resource
Consent consent = populator.populateConsent(request, miiSnapshot);
ValidationResult result = validatorService.validate(consent);
```

### 3. Build & Run the Test Suite

```bash
mvn clean test
```

Key integration and unit test suites:

* `FormDefinitionBuilderTest` — Verifies module ordering, structural `INFO`/`QUESTION` classification, and metadata mapping.

* `SubmissionMapperTest` — Exercises all 12 `SubmissionProblem` codes, clock-skew tolerance, and Base64 signature decoding.

* `FormToConsentIntegrationTest` — End-to-end verification from gICS template to validated FHIR `Consent` across profile versions.

## Interactive Walkthrough

For a step-by-step visual inspection of how profiles, gICS templates, REST sessions, and FHIR `Consent` resources interact, open [`mii_econsent_engine_step_by_step_walkthrough.html`](./mii_econsent_engine_step_by_step_walkthrough.html) locally in a browser or via [GitHub Pages](https://kawamamoruhrinibochum.github.io/eConsentEngine/mii_econsent_engine_step_by_step_walkthrough.html).