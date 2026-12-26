# MII eConsent Engine

[![Interactive Walkthrough](https://img.shields.io/badge/Interactive_Walkthrough-Open_Demo-blue?style=for-the-badge)](https://kawamamoruhrinibochum.github.io/eConsentEngine/mii_econsent_engine_step_by_step_walkthrough.html)

A Java service with a React tablet app that captures patient consent from **gICS exchange-format templates**,
builds validated **HL7 FHIR R4 `Consent`** resources that conform to the MII profiles, collects the signatures of the
patient **and** of the person who explained the consent, and produces a **PDF/A with an electronic seal and a SHA-256 hash**
as proof of what was signed.

> **Status:** working prototype. Data can be kept in **PostgreSQL** (`econsent.storage=postgres`) or, by default, in memory.
> Finished consents are delivered to a FHIR server or to gICS. There is **no staff login** yet. See [Known limits](#known-limits).

---

## Contents

1. [What it does](#what-it-does)
2. [Requirements](#requirements)
3. [Quick start](#quick-start)
4. [Using the system](#using-the-system)
5. [Configuration](#configuration)
   (storage: [PostgreSQL](#storage-memory-or-postgresql); [login and roles](#login-roles-and-audit-log); [Keycloak](#login-with-keycloak-openid-connect); [patient lookup](#patient-lookup-in-the-hospital-system-hl7-v2-via-mirth-connect--nexus-is); [pre-check](#pre-check-is-there-already-a-consent); [Widerruf](#revocation-widerruf); [legal representatives](#forms-signed-by-legal-representatives-parents-children-and-youths))
6. [Electronic seal and PDF](#electronic-seal-and-pdf)
7. [Administration: form versions and policy validity](#administration-form-versions-and-policy-validity)
8. [Delivery to a FHIR server or to gICS](#delivery-to-a-fhir-server-or-to-gics)
9. [REST API](#rest-api)
10. [Status model](#status-model)
11. [Security notes](#security-notes)
12. [Tests](#tests)
13. [Project layout](#project-layout)
14. [Troubleshooting](#troubleshooting)
15. [Known limits](#known-limits)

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

1. Open `http://localhost:5173` and sign in.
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
| **Protokoll** | The audit log (roles Admin and Auditor). |
| **PDF prüfen** | Upload a PDF and see whether these exact bytes were created by this system. |

The menu shows only what the signed-in role may use (see [Login, roles and audit log](#login-roles-and-audit-log)). The patient page (`#/s/<sessionId>`) has no menu and no login.

### Typical hospital workflow

1. The nurse or study staff starts a session and hands over the tablet. Staff choose the form themselves (adult form, child or youth form, form for parents), according to age and custody. The staff screen shows the age range of each form and, when the birth date is known, warns if the form does not fit the age (advice only, nothing is blocked).
2. The tablet first asks the person "Sind das Ihre Angaben?" with the name and birth date staff entered (or the lookup found). "Ja" continues; "Nein" shows "Bitte wenden Sie sich an das Personal" and nothing is saved. Without a name the question is skipped.
3. The patient answers and signs, the tablet is handed back.
4. The doctor or informing person countersigns immediately on the same tablet **or later**
   (**Einwilligungen**, filter "Wartet auf Gegenzeichnung").
   The patient's name field on the signing page is already filled with the name staff entered (or the lookup found); the patient checks it and may change it.
5. The PDF is created automatically when the countersignature is saved. Print it or hand it out from the detail page.

### Age range and birth date

* **Age range of a form (optional).** When a template and profile are uploaded (and later on the version page, in every status) the admin can enter "ab" and "bis" in whole years, for example 7 to 11, 12 to 17, ab 18. Either limit may be empty (= no limit); the ranges of different forms may overlap (a form for parents may cover 0 to 17). A copy of a version keeps the range. It is advice only: staff see the range in the form list and are warned when the person's age does not fit; nothing is blocked and the consent itself is not changed.
* **Birth date.** Staff can type it ("Geburtsdatum", TT.MM.JJJJ) or take it from the patient lookup. It is stored with the session (`consent_session.patient_birth_date`, migration V5), shown on the tablet confirmation and used to calculate the age. It is optional. Like the name it can be read by anyone who has the tablet link (`GET /sessions/{id}/form`); do not hand the link around.
* The first version only uses it for the confirmation and the age note; it is not sent to gICS or FHIR.

### Forms signed by legal representatives (parents, children and youths)

For a child or a youth there are separate forms (for example "Patienteneinwilligung MII (MJ 7-11)", "(MJ 12-17)" and "(Eltern/Sorgeberechtigte)"). They are uploaded like any other form. **Staff choose the right form** by age and custody (the age range of a form helps, see above); the system does not choose for them. Each form is its own consent with its own session: the parents' consent, the child's assent and the youth's consent are delivered separately. If the parents and the child disagree, that is solved before the application is used; the application only records what each of them signed. A child's form that is skipped is simply not started.

* **Who signs is a setting of the form version** ("Wer unterschreibt?"): *Patient* (default) or *Sorgeberechtigte*. It is set when the form is uploaded and can be changed on the version page in every status (it applies to new sessions). A gICS template does not say who signs (that is part of the gICS domain), so it is entered explicitly. A copy of a version keeps it.
* **At the start of a session for such a form** staff see a message and must choose, with no preselection, whether **one** or **both** sorgeberechtigte persons sign. If both have custody, both must sign; if only one has, only that one. Staff decide this and are responsible for it; the system cannot check custody. The number is stored with the session (`consent_session.guardian_count`, migration V6).
* **There is no "will sign later".** The tablet asks for exactly the chosen number of names and signatures at once; the server refuses a submission with a missing second signature, the same name twice, or a second signature when only one is expected. If not everybody is present, staff do not start the session.
* **On the tablet** the first screen asks "Geht es um diese Person?" (name and birth date of the child), then the form is shown and signed as "Name der/des Sorgeberechtigten" (1 or 2 fields with signature pads). The name of the child is never filled in as the name of a signer.
* **Where the signatures go.** The signatures are stored with the submission. The PDF has the sections "Sorgeberechtigte/r" (or "Sorgeberechtigte/r 1" and "2") instead of "Patientin / Patient" and a line saying who signed for the person. The detail page of the consent shows the same. gICS receives the custodians as `<signature>` elements of the signatory types listed in `econsent.delivery.gics.guardian-signature-types` (default `guardian`, because the gICS web form of the domain offers Participant, Guardian and Physician only), with the signature image and the signing date and place; the patient signature fields are left out because the patient did not sign. With one signatory type and two custodians, the first custodian's signature image is sent and both names go into the identifier value (set `econsent.delivery.gics.guardian-identifiers` to the id of the name identifier of that signatory, otherwise no name is sent); the second signature is then only in the PDF of this system. If you add the signatory group "Parents" (First Parent, Second Parent) to the consent template in gICS, set the types to `parent_1,parent_2` and the identifiers to their ids, and each custodian goes into their own element. The signed PDF (with all signatures) is also attached to the gICS consent as a scan (`scans` element of `addConsent`), because gICS accepts "scan or digital signature" as proof of the mandatory signatures; `econsent.delivery.gics.scan` can be `guardian` (default: only these forms), `always` or `never`. The custom fields of the template for the custodians (name, place and date of the 1st and 2nd custodian, as in the parents' template: "Name Sorgeberechtigter1", "Ort Unterschrift Sorgeberechtigter1", "Datum Unterschrift Sorgeberechtigter1" and the same with 2) are sent as `freeTextVals`, so the names show in gICS under "Custom fields"; only fields the template defines are sent, the date as the template's format (dd.MM.yyyy, time zone Europe/Berlin). The doctor's countersignature is sent as `<signature type="physician">` (gICS ignores the old `physicianId` fields next to signature elements). To carry the doctor's name too, set `econsent.delivery.gics.physician-identifier` to the id of the identifier of the signatory "physician"; empty (default) sends none. The FHIR `Consent` resource itself does not carry signatures in this version (see Known limits), so a FHIR server receives the Consent and the PDF as before.
* **gICS must know these signer types.** The signatories named in the settings must exist in the domain and be part of the signature groups of the consent template; the web form of the template shows which ones. The position of the `signature` elements in the request (after `qualityControl`, before `templateType`) and the `scans` element follow the WSDL of the gICS service (checked against a WSDL export); the signatory types were taken from the form a gICS web user sees. A real delivery of a custodian consent has not been confirmed yet. Test one consent first (see the delivery section).
* **A Widerruf of such a consent** is signed by the same number of sorgeberechtigten persons.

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
| `server.address` | `127.0.0.1` | Bind address. Keep it unless the server is behind HTTPS (reverse proxy) and `econsent.auth.mode=local`. |
| `server.port` | `8080` | HTTP port. If you change it, set `VITE_API_BASE` in the frontend too. |
| `spring.servlet.multipart.max-file-size` | `10MB` | Upload limit for templates, profiles and PDFs to check. |
| `econsent.session-ttl-minutes` | `60` | How long a started session stays valid. |
| `econsent.bootstrap.enabled` | `true` | Registers the two bundled templates at start, but only when the storage holds no form version yet. Set `false` to start with no form versions and upload your own. |
| `econsent.storage` | `memory` | `memory` or `postgres`, see [Storage](#storage-memory-or-postgresql). |
| `econsent.db.url`, `db.username`, `db.password`, `db.pool-size`, `db.migrate` | see section | PostgreSQL connection (only with `storage: postgres`). |
| `econsent.auth.mode` | `local` | `local` = users in the database, `off` = **no login** (development only; refused unless `server.address` is a loopback address). `oidc` (Keycloak) is the next step. |
| `econsent.auth.initial-admin-password` | empty | First start only: password of the administrator `admin`. Empty = a random one is written to the log once. Use `${ECONSENT_ADMIN_PASSWORD}`. |
| `econsent.auth.max-failed-logins`, `lock-minutes` | `5`, `15` | Wrong passwords before the account is locked, and for how long. |
| `econsent.auth.idle-timeout-minutes`, `absolute-timeout-hours` | `30`, `12` | Signed out after this long without a request / in any case. |
| `econsent.auth.secure-cookie` | `false` | `true` as soon as the application is served over HTTPS. |
| `econsent.auth.pbkdf2-iterations` | `600000` | Password hashing cost (PBKDF2-HMAC-SHA256). |
| `econsent.cors.allowed-origins` | `http://localhost:5173` | Origins of the React app (comma separated). Cookies are sent only to these. |
| `econsent.catalog.seed-defaults` | `true` | Fills an empty validity catalog from the bundled `policy-validity-rules.json` at start. |
| `econsent.delivery.target` | `none` | Where finished consents go: `none` (off), `fhir` or `gics`. Exactly one target, never both. |
| `econsent.delivery.poll-seconds` | `10` | How often the worker looks for consents to send. |
| `econsent.delivery.max-attempts` | `8` | Attempts before a delivery is marked **failed**. |
| `econsent.delivery.backoff-seconds` / `backoff-max-minutes` | `30` / `30` | Waiting time after the first failure (doubles each time) and its upper limit. |
| `econsent.delivery.timeout-seconds` | `60` | HTTP timeout (gICS can be slow right after it starts). |
| `econsent.delivery.auth.*` | `none` | `type` = `none`, `basic`, `bearer`, `oauth2` (client credentials; for Keycloak) with `username`, `password`, `token`, `token-url`, `client-id`, `client-secret`, `scope`. Use `${...}` environment variables for secrets. |
| `econsent.delivery.fhir.base-url`, `fhir.send-pdf` | empty, `true` | FHIR server base URL; also store the PDF as `DocumentReference`. |
| `econsent.delivery.gics.*` | see section | `base-url`, `service-path`, `signer-id-type`, `signer-id-strip-prefix`, `signing-place`, `template-type`, `quality-control-type`, `quality-control-inspector`, `text-module-state`, `unanswered-state`, `already-exists-pattern`, `revocation.partial-template-file`, `revocation.full-template-file`, `revocation.invalidate`, `revocation.invalidate-qc-type`. |
| `econsent.seal.keystore` | empty | PKCS#12 file with the institution's certificate. Empty means: PDFs are **not sealed**. |
| `econsent.seal.password` | empty | Keystore password. Use `${SEAL_PASSWORD}` and an environment variable. |
| `econsent.seal.alias` | first key | Which key in the keystore to use. |
| `econsent.seal.tsa-url` | empty | RFC 3161 time stamp server. With it the seal becomes PAdES-B-T and proves the time. |

Frontend settings:

| Setting | Where | Meaning |
| :--- | :--- | :--- |
| `VITE_API_BASE` | `frontend/.env.local` | Backend address, default `http://localhost:8080`. |
| port 5173 | `frontend/vite.config.js` | Fixed, because the backend allows only `http://localhost:5173` (`econsent.cors.allowed-origins`). To use another origin change both. |

## Storage: memory or PostgreSQL

`econsent.storage` decides where everything lives: form versions, the policy catalog, sessions, consents with both signatures, PDFs and
the delivery queue.

| Value | Meaning |
| :--- | :--- |
| `memory` (default) | Nothing is kept after the application stops. No database needed; good for trying things out and for the tests. |
| `postgres` | Everything is kept in PostgreSQL. Flyway creates and updates the tables at every start. |

```powershell
$env:ECONSENT_DB_PASSWORD = "choose-a-password"
docker compose up -d                                   # PostgreSQL 17 on 127.0.0.1:5432, data in the volume "econsent-db"
mvn spring-boot:run "-Dspring-boot.run.arguments=--econsent.storage=postgres"
```

(or set `econsent.storage: postgres` in `application.yml`). Settings: `econsent.db.url` (default `jdbc:postgresql://localhost:5432/econsent`),
`econsent.db.username` (`econsent`), `econsent.db.password` (from `ECONSENT_DB_PASSWORD`), `econsent.db.pool-size` (`10`),
`econsent.db.migrate` (`true`; `false` if the schema is managed elsewhere).

What to know:

* **The first start with an empty database** registers the two bundled templates (if `econsent.bootstrap.enabled`) and fills the policy catalog.
  Later starts find the data and do not register them again.
* **Evidence is protected by the database itself.** A PDF can never be changed or deleted, a stored consent can never be deleted or
  changed, and the countersignature can be added once. A consent per session and a PDF per consent are enforced by the database, so
  two requests at the same time cannot create two.
* **The PDF hash survives a restart.** With the in-memory storage a PDF checked after a restart was "not original", because the stored hash was gone.
  With PostgreSQL the hash and the PDF stay, so the check works at any time.
* **Changing the schema later:** add a new file `src/main/resources/db/migration/V2__description.sql`. Never edit a migration that has run.
* **Backup:** back up the database (for example `docker exec econsent-db pg_dump -U econsent econsent > backup.sql`) and, if you seal PDFs, the seal keystore separately.
* **Moving data from memory to PostgreSQL** is not possible (nothing is left after a stop). Start with `postgres` from the beginning.

Database tests: they run only when a test database is given, and use their own temporary schema that is dropped afterwards:

```powershell
$env:ECONSENT_TEST_DB_URL = "jdbc:postgresql://localhost:5432/econsent"
$env:ECONSENT_TEST_DB_USER = "econsent"; $env:ECONSENT_TEST_DB_PASSWORD = $env:ECONSENT_DB_PASSWORD
mvn test -Dtest=JdbcStoresTest
```

## Login, roles and audit log

With `econsent.auth.mode=local` (default) every page of the staff app and every API call except the patient tablet needs a login.

**First start.** When the database has no user, the user `admin` (roles Admin, Staff, Doctor) is created. Its password is
`econsent.auth.initial-admin-password` or, when empty, a random one that is written **once** to the start log
("First administrator created"). `admin` must choose a new password at the first login. Then open **Administration -> Benutzer**
and create the real accounts; give `admin` a strong password or disable it once another administrator exists.

**Roles** (a person can have several; the rights add up):

| Role | May |
| :--- | :--- |
| **Admin** | Forms, validity catalog, activation, delivery, **users**, audit log, Swagger UI. Cannot start sessions or countersign unless it also has those roles. |
| **Staff** (Station) | Start and cancel sessions, start a Widerruf, see consents and PDFs, check PDFs. |
| **Doctor** (informing person) | See consents and PDFs, **countersign** (the signer name is always the display name of the signed-in account; the server ignores any other name. Only the function is chosen, and remembered per user in the browser), see the session list. |
| **Auditor** | **Read only**: consents, PDFs, PDF check, audit log. Cannot start, cancel, countersign or change anything. |

**Patient tablet.** `GET /sessions/{id}/form` and `POST /sessions/{id}/submission` need no login: the session id (a random UUID that staff hand
over, valid for `session-ttl-minutes`; after one submission no different answer is accepted) is the permission. The tablet cannot list or read anything else.

**Sessions and protection.**

* Passwords: at least 12 characters, not containing the user name; stored as PBKDF2-HMAC-SHA256 with salt (`pbkdf2-sha256$...`), never in clear text.
* Login = HttpOnly cookie `econsent_session` (SameSite=Strict); the database stores only the SHA-256 of its value. Idle timeout 30 minutes, absolute 12 hours.
* Every call that changes something must send the header `X-CSRF-Token` (given at login); without it the answer is `403 CSRF`.
* After `max-failed-logins` wrong passwords the account is locked for `lock-minutes` (an administrator can unlock it). Unknown user and wrong password give the same message.
* Changing a password, changing roles or disabling a user signs that person out everywhere. The last enabled administrator cannot be removed, and nobody can disable or demote themselves.
* Unknown paths are denied (`404`); a role that is not allowed gets `403` and the attempt is logged.

**Audit log** (**Protokoll**, `GET /admin/audit`). One line for every access and change: time, user, roles, action, object (consent id, user name ...),
result (`SUCCESS`, `DENIED`, `FAILURE`), IP address. It includes logins (also failed ones), every read of a consent, FHIR resource or PDF, PDF checks,
session start and cancel, countersignature, tablet submissions (user `tablet`), form and validity changes, delivery actions, user administration, and every denied request.
Not logged: the page polling `GET /auth/me` and `GET /admin/delivery`. Entries cannot be changed or deleted through the application, and with PostgreSQL a
database trigger refuses `UPDATE` and `DELETE` on `audit_log`. A database administrator can still empty the table (`TRUNCATE`) or drop it: protect the database account
and ship the log to a log server if you need protection against that. If writing the log fails the request still runs and the error is logged loudly (`AUDIT LOG COULD NOT BE WRITTEN`).

**Development without login.** `--econsent.auth.mode=off` treats everybody as administrator (red banner in the app). The server refuses to start in this mode
unless `server.address` is a loopback address.

**Swagger UI** is only open to a signed-in Admin (the browser sends the login cookie automatically for `GET`). Its "Try it out" cannot add the CSRF header, so
calls that change something are refused there; use the app.

**Forgot the only admin password.** Start once with `--econsent.auth.mode=off`, open **Benutzer**, set a new start password for the admin, stop, start normally.
(Or, with PostgreSQL and the application stopped, delete all rows of `auth_session` and `app_user`: the next start creates a new `admin` with the configured or a random password. Do this only if no other users matter.)

## Login with Keycloak (OpenID Connect)

`econsent.auth.mode=oidc` replaces the local login by Keycloak (or any OpenID Connect provider that issues RS256 JWT access tokens). Users, passwords, two-factor login and
lockouts are then managed **in Keycloak**; the app only maps Keycloak roles to its four roles.

**How it works.** The staff app sends the person to Keycloak (authorization code flow with PKCE, public client `econsent-app`), receives the tokens, and sends the access token as
`Authorization: Bearer ...` with every call. The backend does not trust the app: it checks the signature itself with the keys of Keycloak (`jwks`), the issuer, the expiry,
and that the token was issued for this client (`audience`, or `azp` = client id). Only RS256 is accepted (`none` and HS256 are refused). The app renews the access token shortly before it ends;
when Keycloak ends the session, the login page appears. The patient tablet route needs no login in any mode.

**Try it with Docker.**

```powershell
$env:KEYCLOAK_ADMIN_PASSWORD = "choose-a-password"
docker compose -f docker-compose.keycloak.yml up -d        # Keycloak on http://localhost:8180, realm "econsent" is imported
```

Start the backend with the profile `oidc` (IntelliJ: *Active profiles* = `oidc`, or `--spring.profiles.active=oidc`) and open `http://localhost:5173`. Click **Mit Keycloak anmelden**.
The realm has the roles `ADMIN`, `STAFF`, `DOCTOR`, `AUDITOR` and four sample users `kc-admin`, `kc-staff`, `kc-doctor`, `kc-auditor`, each with the temporary password `Change-me-12345`
(Keycloak asks for a new one at the first login). **Development only**: `start-dev`, no HTTPS, data is not kept when the container is removed. The sample users must be deleted for real use.
Give every user a first and last name in Keycloak: the printed informing person is the token claim `name`.

**Settings** (`econsent.auth.oidc.*`):

| Property | Default | Meaning |
| :--- | :--- | :--- |
| `issuer-uri` | (required) | Exactly the `iss` of the tokens, e.g. `http://localhost:8180/realms/econsent`. |
| `client-id` | `econsent-app` | Public client of the app. |
| `authority` | = `issuer-uri` | Address the browser uses (set it when browser and backend reach Keycloak under different names; `issuer-uri` must still equal the token `iss`). |
| `jwks-uri` | found by discovery | Address of the signing keys. Keys are cached 10 minutes and fetched again when a token names an unknown key (at most every 30 s). |
| `audience` | empty | If set, the token `aud` must contain it. If empty, the token `azp` must equal `client-id`. |
| `scope` | `openid profile` | Scopes the app asks for. |
| `roles-claim` | `realm_access.roles` | Dotted path of the role list in the access token (client roles: `resource_access.econsent-app.roles`). |
| `role-map` | empty | Extra mappings `KeycloakRole=ROLE,...`, e.g. `Aufnahme=STAFF,Oberarzt=DOCTOR`. Without it `ADMIN`, `STAFF`, `DOCTOR`, `AUDITOR`, their lower-case form and `econsent-admin` ... are understood. |
| `username-claim` / `name-claim` | `preferred_username` / `name` | Used for the audit log and as the name of the countersigning person. |
| `clock-skew-seconds` | `60` | Tolerance for `exp` and `nbf`. |
| `http-timeout-seconds` | `5` | Timeout when the backend fetches the keys. |

CORS (`econsent.cors.allowed-origins`) must contain the app address; in Keycloak the client needs that address as redirect URI and web origin (the imported realm has `http://localhost:5173`).

**What is different from `local` mode.**

* No cookie and no CSRF token (a Bearer token is not sent by the browser on its own). Cookies are ignored in this mode.
* **Benutzer** is hidden and `/admin/users`, `/auth/password` answer `404`: manage people in Keycloak. A person without any known role can sign in but sees no page and gets `403`.
* The audit log writes one `auth.login` line per Keycloak session (the claim `sid`), not one per call. Failed logins happen in Keycloak and are logged there.
* Signing out also ends the Keycloak session. A person who is disabled or whose roles change in Keycloak keeps the old roles until the access token ends (default 5 minutes in the sample realm).

**Before real use:** run Keycloak with HTTPS and a real database (not `start-dev`), set the app and the backend to `https` addresses, keep `server.address` on the loopback address or behind a proxy that terminates TLS,
and consider short token lifetimes. The app keeps its tokens in `sessionStorage` (gone when the tab closes) which is the usual choice for a single-page app without its own server side session; a cross-site scripting hole would expose them,
so keep the app free of third-party scripts.

**Status of the tests.** The token checks and role mapping are unit tested with generated RSA keys, the app flow was driven in Chromium against a *fake* Keycloak, and the realm file was only checked as JSON.
It has not been run against a real Keycloak yet: if the import or the first login fails, see the table below.

## Patient lookup in the hospital system (HL7 v2 via Mirth Connect / Nexus IS)

Staff can search the patient in the hospital information system (KIS: Orbis, Nexus, iMedOne ...) instead of typing the patient reference. **Read only**: the application asks, it never writes to the KIS.
The KIS is not contacted directly; an integration engine (Mirth Connect, Nexus IS ...) listens on an MLLP port and answers the query. What the engine has to do is described in [docs/patient-lookup-interface.md](docs/patient-lookup-interface.md).

Off by default. Switch it on:

```yaml
econsent:
  patients:
    lookup: hl7v2-mllp
    hl7:
      host: mirth.klinikum.example
      port: 6661
```

| Property (`econsent.patients.*`) | Default | Meaning |
| :--- | :--- | :--- |
| `lookup` | `none` | `none` = no search panel, staff type the reference. `hl7v2-mllp` = search through the integration engine. |
| `hl7.host`, `hl7.port` | (required) | Address of the MLLP listener. |
| `hl7.tls` | `false` | TLS to the listener (certificate checked with the Java trust store). Use it unless the engine runs on the same machine or a closed network segment. |
| `hl7.timeout-seconds` | `10` | Connect and answer timeout. |
| `hl7.charset` | `UTF-8` | Character set of the messages. Many German systems still use `ISO-8859-15` (the engine and this setting must agree, otherwise umlauts break). |
| `hl7.sending-application` / `-facility` | `ECONSENT` / empty | MSH-3 / MSH-4. |
| `hl7.receiving-application` / `-facility` | `MIRTH` / empty | MSH-5 / MSH-6. |
| `hl7.case-number-field` | `@PV1.19` | Where the case number (Fallnummer) goes in the query (`@PV1.19` visit number, or `@PID.18` account number). |
| `hl7.identifier-type` | empty | PID-3 identifier type that is the patient id (e.g. `PI`). Empty = the first identifier. Patients without it are not shown. |
| `max-results` | `20` | More hits are cut off; staff are told to search more precisely. |
| `ref-prefix` | `Patient/` | Put in front of the patient id to make the patient reference (the same form staff typed before; the gICS delivery removes its `signer-id-strip-prefix`). |

**Using it.** On **Neue Einwilligung** a search panel appears: enter the case number, or family name and birth date (given name is optional), press *Suchen*, press *Übernehmen* at the right row.
Patient reference and name of the session are filled in; they can still be changed by hand. Only the role **Staff** may search. If the engine is down the panel says so and manual entry still works.

**Privacy.** The search is a `POST`, so names and birth dates are not part of any address or proxy log. The audit log records *that* a search was made (`patient.search`, user, time), not what was searched for or found.
Hits are shown on the screen and are not stored; only what staff pick ends up in the session (reference and name), as before. Ask your data protection officer whether this lookup is covered by your processing agreement, and restrict the MLLP port to this server.

**Status of the tests.** The query message, the answer parser, the MLLP framing (including timeouts, closed connections and character sets) and the search screen were tested against a *fake* engine and a fake HL7 answer written for this project.
It has not been tried against a real Mirth, Nexus IS or KIS: every site answers a little differently (field positions, identifier types, character set), and the settings above exist for that reason. Try it first with a test patient and send the engine's raw answer if something does not show.

## Pre-check: is there already a consent?

When staff enter the patient reference on "Einwilligung starten", a note under the reference tells them what the delivery target already holds for this patient and the chosen form. It is **advice only**: it never blocks the start (a new consent can be right after a Widerruf or for a new form version).

| Note | Meaning |
|---|---|
| green "noch keine Einwilligung" | gICS holds nothing for this patient and form |
| yellow "bereits eine gültige Einwilligung …" | the patient currently consents (date, accepted / declined modules) |
| yellow "teilweise widerrufen" | some modules are still consented to, others were withdrawn |
| green "vollständig widerrufen" / "nicht mehr gültig" | everything was withdrawn or the consent is invalidated: a new consent is possible |
| grey "Prüfung nicht möglich" | gICS is down, the target is `none`/`fhir`, or the answer was an error; staff can go on |

Below the note, a list shows the **effective answer per module** of the chosen form (stimmt zu / widerrufen / lehnt ab / teilweise / nicht beantwortet).

* Only for `econsent.delivery.target=gics`. Two read-only SOAP calls, nothing is written: `getCurrentConsentForSignerIdsAndCT` (the newest consent of the template, any version; its date and quality type) and `getCurrentPolicyStatesForSignerIds` (the current state of every policy of the domain). gICS decides there which consent counts per policy, so a partial Widerruf (a consent of the withdrawal template that sets policies WITHDRAWN) is seen. The patient reference becomes the signer id with the same `signer-id-type` / `signer-id-strip-prefix` as the delivery.
* The app maps the policy states back to the modules of the chosen form through their policies (versions are ignored). A module is "stimmt zu" when all its policies are accepted, "widerrufen" when all are withdrawn, "teilweise" when mixed. Text-only modules are not listed.
* The policy states are per domain, not per template: a consent given on another form of the same domain counts too (the note then says "über ein anderes Formular"). If only the policy call fails, the note falls back to the consent of the template.
* A consent counts as invalid when its quality type is `invalidated` or `checked_major_faults`.
* `POST /patients/consent-status` (body `{patientRef, formVersionId}`, role STAFF) is a POST so that the reference does not appear in an address or proxy log.
* Not tried against a real gICS by the author: the request and the answer follow your `gicsService.xml`; the first real check should be compared with the gICS web (Consents list).

## Revocation (Widerruf)

A patient may withdraw a consent completely or only some of its modules. The withdrawal is handled like the consent itself, so there is
evidence of it: the patient signs on the tablet, the informing person countersigns, a PDF is created and sealed, and the result is delivered.

**Flow**

1. Staff opens a **complete** consent (**Einwilligungen** -> detail) and presses **Widerruf starten**. This creates a normal session that points at that consent.
2. On the tablet the patient sees the questions they agreed to, picks what to withdraw (or **Alles widerrufen**), reads the fixed statement and signs.
3. The doctor countersigns as usual (the hand-over link is the same). The PDF is created, titled "Widerruf der Einwilligung", with the
   statement, a table "Widerrufen / Ja (bleibt bestehen) / Nein" and the numbers of both consents.
4. In the lists both consents carry a chip ("Widerruf" / "Widerruf liegt vor"); the detail pages link to each other. The newest consent is the valid state.

**Rules (checked by the server, not only by the screen)**

| Rule | Error |
| :--- | :--- |
| The original must be complete (both signatures) | `409` |
| Only one open or finished Widerruf per consent; cancel an unwanted session first (**Offene Sitzungen**). Enforced in the database too (migration `V3__revocation.sql`) | `409` |
| The original needs at least one "yes" | `409` |
| Only yes -> no is possible, never a new yes | `422 REVOCATION_GRANTS_NEW_CONSENT` |
| At least one answer must change | `422 REVOCATION_CHANGES_NOTHING` |
| Required modules may be withdrawn (the consent then has "no" for them) | - |
| The form version of the original is used, even when a newer one is active | - |
| A finished Widerruf can be withdrawn further (chain); only the newest consent can be revoked | - |

**What the new consent contains.** The complete current answers: withdrawn modules `NO`, the rest unchanged. The statement text is fixed in the
code (`RevocationText`, mirrored in `frontend/src/revocation.js`); its SHA-256 is printed in the PDF footer. **Have the wording checked by your data
protection officer.**

**Delivery.** The Widerruf is queued like any consent but is only sent after the withdrawn consent was delivered (so the order at the target is right).

* Target `gics`: see [Widerruf in gICS](#widerruf-in-gics) below. The Widerruf is stored as a **withdrawal** (template type `REVOCATION`), not as a second consent, and the old consent can be set to invalid.
* Target `fhir`: the new `Consent` and its `DocumentReference` are PUT, then the **old** `Consent` is PUT again with `status=inactive`.

**Not verified.** The FHIR validation of a consent in which *everything* is declined (it may show as "Fehler - Prüfung nötig"), and the delivery of a Widerruf to a real
gICS or FHIR server, were not tried by the author; test this with your own systems. The Java side was only run with stand-ins for Spring/HAPI.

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

### Recording how a signature is written (biometric signature data)

Besides the image of the signature, the tablet can record **how** it was written. This is off by default (`econsent.signature.dynamics.enabled=false`);
when it is off the server throws any such data away, whatever a tablet sends. It works with a **pen tablet** (or a finger or mouse) and with an
**external signature pad** connected to the tablet; both give the same kind of data.

| Data | Pen on the tablet | External pad |
|---|---|---|
| Strokes: x, y and time in ms for every sample | yes (all intermediate samples with `capture.coalesced`) | yes |
| Pressure, tilt (x/y), twist (pen rotation) | what the device reports (a finger or mouse has no pressure) | what the pad reports |
| Contact width and height | what the browser reports | not defined |
| Device: user agent, platform, screen, pixel ratio, time zone, start and end time, size of the pad on screen | yes | yes |
| Pad: vendor, model, serial, firmware, resolution, pressure levels, sample rate | not applicable | what the pad driver reports |

Properties (`econsent.signature.dynamics.*`, all in `application.yml`):

* `enabled`: switch (default `false`).
* `source`: `pointer` (pen, finger or mouse), `pad` (only an external pad; without a connected pad the signature is still accepted, but without movement data) or `auto` (a connected pad if there is one, otherwise pointer).
* `capture.pressure`, `capture.tilt`, `capture.twist`, `capture.contact-size`, `capture.device-info`, `capture.coalesced`: each group can be switched off. The server removes a group that is off even when a tablet sends it. Position and time are always kept when the feature is on.
* `max-points` (default 20000) and `notice` (the sentence the patient reads under the signature field).

What happens with the data: it is stored with the consent (inside the submission), the staff detail page shows a summary (source, strokes, points, duration,
sample rate, which values were available, device, SHA-256 of the strokes), and the PDF carries a visible header line and the entries
`ECONSENT_SignatureDynamics_1` (and `_2` for the second legal representative) in its information dictionary, with the SHA-256 of the stored strokes so
that the PDF can be tied to exactly this data. The summary is always computed again on the server. The data is **not** sent to the delivery target
(gICS and the FHIR Consent have no place for it). Data that is malformed or too large is dropped; the consent itself stays valid. The countersignature of
the doctor does not record movement data yet.

**Data protection:** dynamic signature data is biometric data. Before switching it on, agree with your data protection officer on the legal basis, the
text the patient is told (`notice`) and how long it is kept; it has no separate deletion yet.

**External pad connection:** a pad that the tablet treats as a normal pen input needs nothing more (it appears as a pen). A pad with its own driver or SDK
is connected by a small piece of code of your deployment that sets `window.eConsentPad` (`connected()`, `info()`, `start(onSample)`, `stop()`; contract in
`frontend/src/padBridge.js`). The vendor-specific part is not included, and no pad hardware has been tested.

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
(same JSON format as the file; import checks the whole file first and can replace the catalog). The catalog is stored like the other data (see [Storage](#storage-memory-or-postgresql)).

### Leftover placeholders in the template text

Templates from gICS often contain text the hospital has to fill in (biobank operator, treating institution, contact point). The engine never
changes the template text (it must stay identical to gICS), so it **checks** it instead. When a draft is created, and again at activation, the
template (and the modules it uses) is scanned for:

| Kind | Example |
|---|---|
| `PLACEHOLDER` | bracket text such as `[Name des Biobank-Betreibers]` |
| `CHOICE` | bracket text with "falls zutreffend" / "if applicable" |
| `RED` | text coloured red (the usual "fill this in" marker) |
| `NOTE` | words like ANPASSEN, TODO, FIXME, "bitte ergänzen", "hier einfügen", Platzhalter |

* The version page lists every finding with its place (template or module). The draft list shows a warning with the count.
* **Activation is blocked** while there are findings, unless the admin enters a **reason** (at least 10 characters). The reason, the user and the
  time are stored with the form version, shown on its page and written to the audit log (`form.placeholders.confirmed`).
* The clean way: fix the text in gICS (new template version), upload it, activate it without a reason.
* The one-step upload (`POST /form-versions`) is refused with `422` (stage `placeholders`) when a template has findings; use the draft flow.
* The bundled MII templates (1.7.b with PROM and 1.6.d) contain such bracket text in their official wording. They are registered at start with an automatic reason ("Bundled MII template as published ...", user `system (bootstrap)`), so the version page shows the confirmation. For real use upload your hospital's own template with the text fixed in gICS.
* The **gICS withdrawal templates** (partial / full) are checked the same way: `PUT /admin/gics-withdrawal-templates/{slot}?placeholderReason=...`
  (audit action `withdrawal.placeholders.confirmed`). Without a reason the answer is `422` with the findings.
* Stored in column `placeholder_confirmation` (migration `V7`).

### Bundled forms and the one-step upload

* The MII Broad Consent templates 1.7.b (with PROM module) and 1.6.d are registered at start (`econsent.bootstrap.enabled`), using the catalog.
* `POST /form-versions` (multipart: `template`, `profile`, optional `templateKey`) uploads and activates in one step. It is refused with `422`
  (stage `validity`) when a policy is not in the catalog; use the draft flow then. Request examples: [`docs/requests.http`](docs/requests.http).
* Profile files for other MII versions (1.0.8, 1.0.9, 1.1.0) are in `src/main/resources`.

## Delivery to a FHIR server or to gICS

Finished consents (**complete**: patient and staff have signed) are sent in the background to **one** target. The target is chosen by
`econsent.delivery.target`; it is `none` by default, so nothing leaves the system until you configure it. The consent is never lost when a
target is down: the worker keeps the delivery in a queue, retries with growing waiting times (`backoff-*`) and marks it **failed** after
`max-attempts`. The page **Administration → Zustellung** shows the target, the counts, the last error of every consent, a connection test and a
button "Erneut senden" for failed ones (`POST /admin/delivery/{consentId}/retry`). A consent that was sent is never sent again.

### Target `fhir`

```yaml
econsent:
  delivery:
    target: fhir
    fhir:
      base-url: http://localhost:8090/fhir
      send-pdf: true
```

* The `Consent` is stored with `PUT [base]/Consent/[consentId]`, so a repeated delivery overwrites instead of duplicating.
  The server must accept client-assigned ids (HAPI JPA does) and must know the patient the Consent refers to.
* With `send-pdf: true` the PDF is stored as `DocumentReference/[consentId]-pdf` (base64 content, SHA-256 as identifier
  `urn:econsent:pdf-sha256`, related to the Consent).
* Connection test: reads `[base]/metadata`.

### Target `gics`

The gICS server (run in Docker, see the gICS handbook v2026.2) receives the consent through its SOAP service `addConsent`.

```yaml
econsent:
  delivery:
    target: gics
    gics:
      base-url: http://localhost:8080          # where the gICS container answers (check your Docker port mapping)
      service-path: /gics/gicsService          # default
      signer-id-type: Pseudonym                # name of the gICS patient identifier type of your domain
      signer-id-strip-prefix: "Patient/"       # removed from the patient reference before it is used as id
      signing-place: Klinik                    # optional
      template-type: CONSENT
      quality-control-type: ''                 # empty: no quality control block
      quality-control-inspector: eConsent
    auth:
      type: none                               # or oauth2 when gICS is protected by Keycloak
```

What must be prepared in gICS first:

1. The **consent template must exist in gICS**: import the same exchange-format file (domain, name, version) that you uploaded here.
   Otherwise gICS refuses the consent ("unknown template").
2. The identifier type in `signer-id-type` must exist in the gICS domain. The patient reference entered by staff is sent as the id of that type.
3. gICS wants a state for **every** module of the template, also the text-only ones (intro texts, Geltungsdauer, Widerrufsrecht), otherwise it answers "missing module ...". The engine sends all modules of the uploaded template: answered questions as `ACCEPTED` / `DECLINED`, text-only modules with `gics.text-module-state` (default `ACCEPTED`), a question without answer with `gics.unanswered-state` (default `UNKNOWN`). The signatures are sent as images.
4. If gICS runs with Keycloak, set `auth.type: oauth2` with `token-url`, `client-id`, `client-secret` (from the environment).

If an attempt times out although gICS stored the consent, the next attempt gets "already exists" from gICS. The engine treats a fault that matches `gics.already-exists-pattern` as **delivered** (the key of a consent is template, signer id and signing time, so it can only be the same consent). Adjust the pattern to the exact text of your gICS if needed.

Connection test: reads the WSDL (`[base][service-path]?wsdl`). A SOAP fault from gICS (for example unknown template) is **not** retried automatically,
because retrying cannot fix it; the delivery is marked failed with gICS's message. Fix the cause and press "Erneut senden".

The SOAP message follows the example of the gICS handbook. It was tested here against a stand-in server only, **not** against a real gICS:
send one test consent and check it in the gICS web interface before relying on it.

#### Widerruf in gICS

gICS keeps consents and withdrawals apart (dashboard: "10 consents, 2 withdrawals"). So a Widerruf is sent as a consent of a **withdrawal template**:

1. Import the MII withdrawal templates into gICS (partial and complete; the version must be a plain `major.minor` number such as `1.1`) and export them again as exchange format files, or use the original files.
2. **Upload both files in the app:** *Administration -> gICS-Widerruf* (role Admin). Each file is checked (it must contain a withdrawal template of type `REVOCATION`) and stored in the database, so they survive a restart and need no path on the server. The page lists the template key, the number of modules and a **coverage check**: policies of active forms that no module of the partial template covers are shown in red, because a Widerruf for them could not be sent to gICS. A newly uploaded file is used from the next Widerruf on, no restart needed.
3. Alternatively (or as a fallback) name the files in `application.yml`; an uploaded template wins over the file of the same kind:

```yaml
econsent:
  delivery:
    gics:
      revocation:
        partial-template-file: C:/econsent/teilwiderruf.json
        full-template-file: C:/econsent/vollwiderruf.json
        invalidate: full                 # full | always | never
        invalidate-qc-type: invalidated  # quality type with status INVALID
```

What is sent for a Widerruf: `addConsent` with the withdrawal template (`templateType` REVOCATION, the patient's signature only; gICS withdrawal templates take no physician signature). Then `setQCForConsent` sets the withdrawn consent to the quality type `invalidated`, so it is no longer shown as valid.

* **Complete withdrawal** (nothing left with "yes"): the complete template is used, its withdrawal module is `WITHDRAWN`. If no complete template is configured, the partial one is used with every module that covers a policy.
* **Partial withdrawal**: the engine takes the policies of the withdrawn modules (from the consent template) and sets every module of the partial withdrawal template that covers one of these policies to `WITHDRAWN`; all others, and all text modules, are `NOT_CHOSEN`. If no module covers them, the delivery stops with a message that names the policies.
* `invalidate: full` (default) invalidates the old consent **only for a complete withdrawal**. After a partial withdrawal the old consent still carries the modules that stay in force, so it must remain valid; gICS combines it with the withdrawal. Use `always` if your process wants it invalid anyway (then the remaining permissions disappear from the gICS view), `never` to leave quality states alone.
* Sending the same Widerruf again is safe: "already exists" counts as sent, and the invalidation is repeated.
* Without the template files a Widerruf is **not** sent (message "no gICS withdrawal template is configured"); it is never sent as a normal consent.

Not tried against your gICS by the author: the SOAP request for `setQCForConsent` follows your service description (`gicsService.xml`), and the module mapping follows the two MII templates. The first real Widerruf should be checked in the gICS web (withdrawal listed, old consent "Invalidated").

## REST API

Interactive documentation: `http://localhost:8080/swagger-ui.html`. Errors are RFC 9457 problem responses
(`404` not found, `409` conflict, `410` session expired, `400` bad input, `422` not acceptable with a `problems` list).

Which role may call what is listed in [Login, roles and audit log](#login-roles-and-audit-log); `401` = not signed in, `403` = role not allowed or CSRF token missing.

| Method | Path | Purpose |
| :--- | :--- | :--- |
| `POST` | `/auth/login` | `{username, password}` -> sets the cookie, returns `{username, displayName, roles, csrfToken, mustChangePassword, mode}`. `401` wrong, `429` locked. |
| `POST` | `/auth/logout` | Ends the login. |
| `GET` | `/auth/me` | Who is signed in (also returns the CSRF token). |
| `POST` | `/auth/password` | `{oldPassword, newPassword}`. |
| `GET`, `POST` | `/admin/users` | List / create users (Admin). |
| `PUT` | `/admin/users/{id}` | Display name, roles, enabled (Admin). |
| `POST` | `/admin/users/{id}/password`, `/unlock` | Set a start password (user must change it) / unlock (Admin). |
| `GET` | `/admin/audit?from=&to=&actor=&action=&outcome=&limit=&offset=` | Audit log, newest first (Admin, Auditor). `action` may end with `*`. |
| `GET` | `/form-versions` | Active form versions. |
| `POST` | `/patients/consent-status` | Pre-check (Staff): body `{patientRef, formVersionId}`; answer `{checked, state NONE\|VALID\|PARTLY_WITHDRAWN\|WITHDRAWN\|INVALID, signedAt, accepted, declined, withdrawn, modules[{name,state}], message}`; `checked=false` when the target cannot be asked. See [Pre-check](#pre-check-is-there-already-a-consent). |
| `POST` | `/consents/{id}/revocation` | Start a Widerruf session for a complete consent (Staff). `201` like `POST /sessions`; `409` see [Revocation](#revocation-widerruf). |
| `POST` | `/form-versions` | Upload and check template + profile (multipart). |
| `POST` | `/form-versions/{id}/retire` | Retire a version. |
| `GET` | `/admin/form-versions` | All versions (draft, active, retired) with policies and validity. |
| `POST` | `/admin/form-drafts` | Upload template + profile as a draft (multipart; optional `minAgeYears`, `maxAgeYears`, `signerRole`). Lists policies, marks missing validity. |
| `PUT` | `/admin/form-versions/{id}/signer-role` | Who signs the form, `{signerRole: "PATIENT" or "GUARDIAN"}` (Admin, every status). `400` for another value. |
| `PUT` | `/admin/form-versions/{id}/age-range` | Age range of a form in whole years, `{minAgeYears, maxAgeYears}`, either may be null (Admin, every status). `400` when from > to or outside 0 to 120. |
| `PUT` | `/admin/form-versions/{id}/validity` | Enter validity (`rules`: code, durationYears, inclusiveEndDay) on a draft. |
| `POST` | `/admin/form-versions/{id}/activate` | Check with the engine and activate (`retireOthers`, `rememberInCatalog`). `422` while a validity is missing. |
| `POST` | `/admin/form-versions/{id}/copy` | New draft from an existing version, to change its validity. |
| `POST` | `/admin/form-versions/{id}/retire`, `/reactivate` | Take out of use / back into use. |
| `DELETE` | `/admin/form-versions/{id}` | Delete a draft. |
| `GET` | `/admin/form-versions/{id}/preview` | The form as the tablet shows it. |
| `GET` | `/admin/delivery` | Target, counts and one record per complete consent. |
| `POST` | `/admin/delivery/{consentId}/retry` | Send a failed delivery again. |
| `POST` | `/admin/delivery/test` | Test the connection to the target (always `200` with `ok` and a message). |
| `GET` | `/admin/gics-withdrawal-templates` | The two withdrawal template slots (`PARTIAL`, `FULL`) with key, module counts, checksum, upload time and uncovered policies (Admin). |
| `PUT`, `DELETE` | `/admin/gics-withdrawal-templates/{slot}` | Upload (body = the exchange format file) / delete a withdrawal template (Admin). `422` with the reason if it is not a withdrawal template. |
| `GET`, `PUT`, `DELETE` | `/admin/policy-validity` | Catalog of validity per policy code (`DELETE ?code=`). |
| `GET`, `POST` | `/admin/policy-validity/export`, `/import` | Rules file in the format of `policy-validity-rules.json`. |
| `POST` | `/sessions` | Staff start a session (`formVersionId`, `patientRef`, `organizationRef`, `patientName`, `institutionName`, optional `patientBirthDate` as `1980-02-29`; `guardianCount` 1 or 2, required for a form whose signer role is `GUARDIAN` and refused for any other form). The submission of the tablet may carry `secondSignature` (same shape as `signature`), required exactly when `guardianCount` is 2. |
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

* There is a login with four roles and an audit log (see [Login, roles and audit log](#login-roles-and-audit-log)). The backend still listens on `127.0.0.1` only.
  Before it is reachable from a network put it behind HTTPS (reverse proxy), set `econsent.auth.secure-cookie=true`, add the real origin to `econsent.cors.allowed-origins`, and never use `econsent.auth.mode=off`.
* Over plain HTTP the login cookie and passwords travel unencrypted: HTTPS is required outside this computer.
* The patient page has a link to the countersignature page for the handover; it needs a signed-in Doctor, the tablet itself is not logged in.
* Swagger UI and `/v3/api-docs` are on but limited to Admin. For production set `springdoc.swagger-ui.enabled=false` and `springdoc.api-docs.enabled=false`.
* The sealing password belongs in an environment variable or a secret store, never in the repository.
* Template HTML is sanitised before it is shown on the tablet (no scripts, links, forms, images). The PDF takes only text
  from the template.
* The tablet never sends patient or organisation identity; they come from the staff-created session.
* With `econsent.storage=postgres` the database holds patient data and signatures: protect it like the rest of the hospital data (disk encryption, access limited to the application, backups, retention rules). The password comes from `ECONSENT_DB_PASSWORD`, never from a file. The audit log is in the same database (`audit_log`).

## Tests

```powershell
mvn clean test                  # backend, about 200 tests, 1 minute
cd frontend
npm test                        # frontend logic: answers, API client, storage, signature geometry, routes, staff helpers
```

Highlights: `FormToConsentIntegrationTest` (template to validated FHIR across profile versions, including narrative equals form text),
`SubmissionMapperTest` (all rejection codes), `SessionServiceTest`, `ConsentServiceTest` (countersignature, list, races),
`ConsentPdfServiceTest` (hash, write-once, verify, readable names), `AdminDraftFlowTest` (draft, missing validity, activation, copy, catalog), `TemplatePolicyScannerTest`, `PdfLayoutTest`, `PdfBoxConsentRendererTest` and `DssPdfSealerTest`
(real PDF and real seal with a throw-away certificate), `AuthServiceTest` and `AccessAndGateTest` (login, lockout, timeouts, CSRF, the role matrix, audit entries, last-admin guard), `OidcTest` (token signature, expiry, issuer, audience, key rotation, role mapping, the gate in oidc mode).

The screens are not covered by `npm test`; they were driven in Chromium against `frontend/mock/server.mjs`.

## Project layout

```text
MII_eConsent_Engine
├── pom.xml
├── docs/                         requests.http (IntelliJ HTTP client), pdf-and-seal.md
├── frontend/                     React tablet and staff app (Vite), mock API in frontend/mock
│   └── src/                      PatientFlow, StaffStart, ConsentList, ConsentDetail, Countersign,
│                                 SessionList, VerifyPdf, AuthGate (login), AdminUsers, AdminAudit, api.js, auth.js, storage.js, staff.js ...
└── src/main
    ├── java/org/example
    │   ├── consent/              engine: loader, populator (FHIR Consent), form, submission mapper
    │   ├── validation/           HAPI FHIR validator, snapshot generation
    │   ├── structureDefinition/  profile version detection
    │   ├── tools/                loading profiles, code systems, value sets
    │   └── app/                  the application
    │       ├── domain/           FormVersion, ConsentSession, StoredConsent, Countersignature, ConsentPdf
    │       ├── auth/             users, roles, password hashing, login service, access rules, request gate, audit log (memory + JDBC)
    │       ├── store/            store interfaces, in-memory stores, and `jdbc/` (PostgreSQL)
    │       ├── service/          FormUpload, FormVersion, Session, Consent, ConsentPdf services
    │       ├── pdf/              layout (pure), PDFBox renderer (PDF/A), seal (DSS, PAdES)
    │       └── web/              controllers, DTOs, error handler, login and CORS filters, wiring (AppConfig, AuthConfig), bootstrap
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
| Zustellung: "The server cannot be reached" | Wrong `base-url`, container not running, or port mapping. Use the connection test; the delivery is retried by itself. |
| Zustellung: gICS refused "missing module ..." | Fixed from this version on: all template modules are sent. If it still appears, the template in gICS has another module list than the uploaded file: import the same file. |
| Zustellung: gICS refused "unknown template" | Import the template into gICS (same domain, name and version), then "Erneut senden". |
| Start fails with "Delivery settings are wrong" | A required delivery property is missing for the chosen target (the message names it). |
| Start log shows `First administrator created` with a password | Use it for `admin` (user name `admin`); you must change it. It is shown once. Set `econsent.auth.initial-admin-password` to choose it yourself. |
| Every page shows the login again / "Ihre Sitzung ist abgelaufen" | Idle timeout (30 min) or the account was changed/disabled. Sign in again. |
| Login says "Too many failed logins" | The account is locked for 15 minutes; an Admin can unlock it under Benutzer. |
| `403 CSRF` | The page was open from before a restart or login in another tab. Reload the page. |
| Start fails: `econsent.auth.mode=off is only allowed while server.address is a loopback address` | Intended: no login is only allowed on this computer. |
| Browser cannot log in from another address | The login cookie is `SameSite=Strict` and CORS allows only `econsent.cors.allowed-origins`; open the app on `http://localhost:5173`. |
| Keycloak: "Invalid parameter: redirect_uri" | The app is not opened on exactly `http://localhost:5173/`, or the client in Keycloak lacks that redirect URI. |
| Keycloak login works but every call is `401` | The backend refused the token. Look at the backend log: issuer differs from `issuer-uri` (the `iss` is exactly what Keycloak's address was when the token was issued, e.g. `localhost` vs `127.0.0.1`), token expired, wrong audience, or the keys cannot be fetched. |
| Signed in, but "no access" everywhere | The token has none of the four roles. Give the user a realm role `ADMIN`/`STAFF`/`DOCTOR`/`AUDITOR`, or map your own names with `role-map`, or set `roles-claim` for client roles. |
| Browser console: CORS error on the token call | Add the app address as *Web origin* of the client `econsent-app` in Keycloak. |
| Start fails: `econsent.auth.oidc.issuer-uri is required` | Mode `oidc` without the setting; use the profile `oidc` or set it. |
| Keycloak container does not start: `KEYCLOAK_ADMIN_PASSWORD` | Set the environment variable before `docker compose -f docker-compose.keycloak.yml up`. |
| Patient search says "cannot be reached" | Wrong `hl7.host`/`port`, the channel in Mirth is not started, or a firewall. Check from the server: `Test-NetConnection host -Port 6661`. |
| Patient search says "did not answer in time" | The channel needs longer than `hl7.timeout-seconds`, or it does not send an answer back (response must be sent by the channel, not only an ACK). |
| Patient search finds nobody, but the patient exists | The channel returns other field positions. Look at the raw message in the Mirth dashboard; adjust `hl7.case-number-field` and `hl7.identifier-type`, or the channel transformer (see docs/patient-lookup-interface.md). |
| Umlauts in names are wrong | `hl7.charset` and the character set of the channel differ (`UTF-8` vs `ISO-8859-15`). |
| Widerruf start: `409 ... already has a withdrawal` | A Widerruf session exists for this consent (maybe expired and unused). Cancel it under **Offene Sitzungen**, then start again. |
| Widerruf consent is **Fehler - Prüfung nötig** after withdrawing everything | The FHIR validation may reject a consent with only declined modules. See the messages on the detail page and the server log; please report the text. |
| Zustellung of a Widerruf: "no gICS withdrawal template is configured" | Upload the templates under *Administration -> gICS-Widerruf* (or set `econsent.delivery.gics.revocation.partial-template-file` / `full-template-file`), see [Widerruf in gICS](#widerruf-in-gics). |
| Zustellung of a Widerruf: "No module of the gICS withdrawal template ... covers the withdrawn policies" | The withdrawal template has no module with the policies of the withdrawn question. Check the policy keys in the template files. |
| Zustellung of a Widerruf: "refused to invalidate" | The quality type in `revocation.invalidate-qc-type` does not exist in the gICS domain, or the old consent is not found (template, signer id or signing time differ). The withdrawal itself is already stored; use "Erneut senden". |
| Data gone after restart | `econsent.storage` is `memory` (default). Use `postgres`, see [Storage](#storage-memory-or-postgresql). |
| Start fails: "The database cannot be reached" | PostgreSQL is not running, or `econsent.db.url`, user or `ECONSENT_DB_PASSWORD` is wrong. Start it with `docker compose up -d` and check `docker compose ps`. |
| Start fails: "The database migration failed" | The schema was changed by hand or a migration file was edited. Migrations are never edited after they ran; restore a backup or use a new empty database. |
| "Validate failed" / checksum mismatch from Flyway | A file in `db/migration` was changed after it was applied. Revert the file and add a new `V2__...sql` for changes. |
| `UPDATE ... is not allowed` / `cannot be changed` from the database | Intended: signed consents and PDFs are protected by database triggers. Only the countersignature can be added, once. |

## Known limits

* Biometric signature data: no vendor driver for external signature pads is included (only the `window.eConsentPad` contract), the doctor's countersignature records none, it is not sent to gICS or the FHIR server, and it has no separate retention or deletion yet.

* With `econsent.storage=memory` (default) all data is lost on restart; use `postgres` for real use.
* Form versions, consents and PDFs are never deleted by the application; there is no retention or deletion function yet (needed for GDPR erasure and retention rules).
* Login is either local users or Keycloak (`oidc`). Local mode has no self-service password reset (an Admin sets a start password) and no two-factor login; use Keycloak for those. The Keycloak login was not run against a real Keycloak by the author of this version.
* The audit log is not tamper-proof against a database administrator and is not exported anywhere; the application never deletes it (no retention function yet).
* With `econsent.storage=memory` the delivery queue and the consents are lost on restart. With `postgres` they survive: the queue continues where it stopped, and complete consents without a record are queued at the start.
* The gICS delivery uses SOAP and was tested against a gICS in Docker. gICS refuses a second identical consent ("already exists"); that answer counts as delivered.
* Delivery secrets belong in environment variables.
* The patient lookup speaks HL7 v2 (QBP^Q22 over MLLP) only and was not tried against a real engine; FHIR `Patient` search, IHE PIX and a direct KIS connection are not built. The pre-check (is there already a consent?) is advice only; it relies on the policy states of gICS; a withdrawal made in a template whose modules have no policies cannot be seen.
* Revocation is built as a new consent with changed answers (see [Revocation](#revocation-widerruf)); a partial restart of a withdrawn consent and interpreters are not modelled.
* Legal representatives: who has custody is decided by staff and never checked; there is no hint at the 18th birthday (when the youth must sign alone); the signatures of the sorgeberechtigten are not part of the FHIR `Consent` resource, and the gICS request for them was not tried against a real gICS. A child's form that staff skip leaves no record (a reason can be added if needed).
* Two site-specific placeholders of the MII text (biobank details) are still blank.
* The legal level of the signature is a *simple* electronic signature on a tablet plus an institutional seal. Whether this is
  enough for your study must be confirmed with your data protection officer and ethics committee.
* German user interface only.