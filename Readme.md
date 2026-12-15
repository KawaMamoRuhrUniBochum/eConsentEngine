[![Interactive Walkthrough](https://img.shields.io/badge/Interactive_Walkthrough-Open_Demo-blue?style=for-the-badge)](https://kawamamoruhrinibochum.github.io/eConsentEngine/consent_engine_walkthrough.html)# MII eConsent Engine

**A Java library bridging gICS consent templates, tablet capture workflows, and validated HL7 FHIR R4 `Consent` resources for the German Medical Informatics Initiative (MII).**

## Introduction & Problem Statement

In German university hospitals participating in the **Medical Informatics Initiative (MII)**, patient broad consent is authored and managed in **gICS** (Generic Informed Consent Service), presented digitally to patients on clinical tablets, and exchanged across data integration centers (DIZ) as **HL7 FHIR R4 `Consent`** resources conforming to strict MII StructureDefinitions (`mii-pr-consent-einwilligung`).

Translating a gICS export into a profile-conformant FHIR resource involves non-trivial challenges:

* **Version Drift Across Profiles:** MII profile versions (e.g., `v1.0.8` vs. `v2026.0.0` / `v1.1.0`) pin different terminology systems, base profiles (`HL7 Consent` vs. `ConsentManagementConsent`), and slicing discriminators.
* **Separation of Concerns:** Clinical tablets should remain thin presentation clients—free of FHIR rules, composite policy keys, or template placeholder parsing—while still guaranteeing that the text shown to the patient matches the XHTML narrative sealed inside the final `Consent`.
* **Zero-Trust Submission Validation:** Patient and organization identifiers must never be trusted from the client payload, omitted questions must never silently default to `deny`, and every validation violation must be surfaced atomically.

The **MII eConsent Engine** solves this by separating consent processing into three deterministic stages: **Form Generation**, **Zero-Trust Submission Mapping**, and **Profile-Aware FHIR Population & Validation**.

## High-Level Architecture

```mermaid
flowchart LR
    subgraph Inputs ["1. Configuration & Definitions"]
        EXCHANGE["gICS Exchange JSON<br/><i>(Domain, Policies, Modules, Template)</i>"]
        PROF["MII FHIR Profile<br/><i>(StructureDefinition Differential)</i>"]
    end

    subgraph Core ["2. MII eConsent Engine"]
        LOAD["ConsentTemplateLoader<br/>& ModuleResolver"]
        CFG["ConfigurationExtractor<br/>& SnapshotGenerator"]
        FORM["FormDefinitionBuilder<br/>& NarrativeBuilder"]
        MAP["SubmissionMapper<br/><i>(Zero-Trust Validator)</i>"]
        POP["ConsentPopulator<br/>& ProvisionBuilder"]
        VAL["FhirValidatorService<br/><i>(HAPI Instance Validator)</i>"]
    end

    subgraph Runtime ["3. Clinical Runtime & Output"]
        TAB["Tablet UI<br/><i>(FormDefinition -> TabletSubmission)</i>"]
        CTX["Backend SessionContext<br/><i>(Trusted Patient & Org IDs)</i>"]
        FHIR["Validated HL7 FHIR R4<br/>Consent Resource"]
    end

    EXCHANGE --> LOAD
    PROF --> CFG
    LOAD --> CFG
    CFG --> FORM
    FORM -- "FormDefinition (HTML)" --> TAB
    TAB -- "TabletSubmission (YES/NO + Sig)" --> MAP
    CTX -- "SessionContext" --> MAP
    MAP -- "ConsentRequest" --> POP
    CFG --> POP
    POP --> VAL
    VAL --> FHIR
```

## Key Capabilities

* **Profile-Adaptive Configuration:** Dynamically inspects the target `StructureDefinition` differential and expands full snapshots on top of base profiles, automatically resolving LOINC and MII category slices across profile releases without hard-coded overrides.
* **Thin-Client Tablet Form Contract (`FormDefinition`):** Sorts modules by `orderNumber`, classifies informational headers vs. actionable questions structurally (by assigned policies rather than fragile module names), resolves institution placeholders, and emits clean, pre-rendered HTML blocks.
* **Atomic, Zero-Trust Submission Validation (`SubmissionMapper`):** Merges untrusted tablet answers (`YES` / `NO`) and Base64 signatures with backend-owned `SessionContext` identities, enforcing completeness, mandatory consent rules, signature integrity, and clock-skew bounds (`±5 min`).
* **XHTML-Safe Narrative & Provision Generation:** Guarantees that the legal text sealed in `Consent.text` is valid XHTML (refusing creation on malformed markup) and maps every module decision into nested `permit` / `deny` `Consent.provision` entries with ISO-8601 validity periods.
* **Built-in HAPI FHIR Validation:** Verifies generated `Consent` instances against the generated profile snapshot and loaded terminology code systems/value sets prior to persistence or downstream delivery.

## End-to-End Sequence Flow

```mermaid
sequenceDiagram
    autonumber
    actor Staff as Clinical Staff / Backend
    participant Engine as ConsentPopulator & Builders
    participant Tablet as Patient Tablet UI
    participant Mapper as SubmissionMapper
    participant Validator as FhirValidatorService

    Staff->>Engine: Load gICS JSON & generate MII Profile Snapshot
    Staff->>Engine: buildFormDefinition(templateKey, miiProfile, textContext)
    Engine-->>Tablet: FormDefinition (ordered INFO & QUESTION HTML blocks)

    Note over Tablet: Patient reviews resolved text,<br/>answers questions, and signs

    Tablet-->>Staff: TabletSubmission (idempotencyKey, answers, signature, signedAt)
    Staff->>Mapper: toRequest(formDefinition, sessionContext, tabletSubmission)

    alt Validation Fails (Missing, Mandatory Declined, Bad Sig, Future Timestamp)
        Mapper-->>Staff: throws SubmissionRejectedException (all SubmissionProblems)
    else Validation Succeeds
        Mapper-->>Staff: ConsentRequest (ACCEPTED/DECLINED + decoded SignatureData)
        Staff->>Engine: populateConsent(consentRequest, miiProfile)
        Engine-->>Staff: FHIR R4 Consent (Categories, XHTML Narrative, Provisions)
        Staff->>Validator: validate(consent)
        Validator-->>Staff: ValidationResult (Errors & Terminology Warnings)
    end
```

## Submission Validation Rules

`SubmissionMapper` evaluates the entire `TabletSubmission` against `FormDefinition` and `SessionContext` in a single pass, accumulating all violations into `SubmissionRejectedException`:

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

### 2. Build & Run the Test Suite

```bash
mvn clean test
```

Key integration and unit test suites:

* `FormDefinitionBuilderTest` — Verifies module ordering, structural `INFO`/`QUESTION` classification, and metadata mapping.
* `SubmissionMapperTest` — Exercises all 12 `SubmissionProblem` codes, clock-skew tolerance, and Base64 signature decoding.
* `FormToConsentIntegrationTest` — End-to-end verification from gICS template to validated FHIR `Consent` across profile versions.

## Integration Notes (`PATCHES.md`)

When integrating `FormDefinitionBuilder` into an existing checkout of the core engine, verify that the two bridge methods documented in `PATCHES.md` are applied:

1. `NarrativeBuilder.renderForForm(String rawHtml, ConsentTemplate consentTemplate, ConsentRequest request, TemplateConfiguration config)`
2. `ConsentPopulator.buildFormDefinition(String templateKey, StructureDefinition miiProfile, ConsentRequest textContext)`