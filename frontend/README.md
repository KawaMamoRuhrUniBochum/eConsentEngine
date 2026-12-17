# Tablet app (React)

The patient-facing front end of the consent engine, plus a small staff page to start a session.
It talks to the Spring backend (`org.example.app.web.EConsentApplication`) over the REST API.

## Run

```bash
cd frontend
npm install
npm run dev          # http://localhost:5173
```

The backend must run on `http://localhost:8080` (change with `VITE_API_BASE` in `.env.local`).
The page has to be opened on **http://localhost:5173**, because `CorsConfig` in the backend only allows that origin.

No backend at hand? `npm run mock` starts a stand-in API with the same paths, status codes and problem codes
(real 1.7.b form text). Patient references ending in `EXPIRED`, `EVIL`, `FLAKY`, `DOWN`, `ATTN` or `CSOUT` provoke failures,
see the header of `mock/server.mjs`.

## Use

**Staff** (top menu, shown on every staff page):

- **Neue Einwilligung**: pick the form version, enter patient reference, institution and (optionally) the patient's name,
  "Sitzung starten", then "Auf diesem Tablet öffnen" (or copy the link `http://localhost:5173/#/s/<sessionId>`).
- **Einwilligungen**: all consents, newest first, with filter (waiting for countersignature / complete / error) and search
  (name, patient reference, number). The menu shows how many wait for the countersignature. Refreshes every 30 seconds.
- **Einwilligung öffnen**: the signed text, both signatures, a print copy for the patient (browser print, menu and buttons
  are hidden) and the FHIR resource.
- **Gegenzeichnung**: the person who explained the consent enters name and function and signs. Right after the patient
  the tablet shows "Bitte geben Sie das Gerät an das Personal zurück" with a link to this page; it can also be done later
  from the list or detail page, on any device. Name and function are prefilled from **Einstellungen**.
- **PDF**: a complete consent has a PDF (download, SHA-256, seal status) on its detail page.
- **PDF prüfen**: upload a PDF; the system says whether these exact bytes are a document it created. See `docs/pdf-and-seal.md`.
- **Offene Sitzungen**: sessions that were started but not submitted; open again on this tablet, copy the link or cancel.

**Patient** (`#/s/<sessionId>`, no menu): reads, answers every question Ja/Nein, checks the answers, writes name and signature.
The app sends one `POST /sessions/{id}/submission` with an idempotency key.

A consent counts as complete (and is only then meant for delivery to the target server) when both signatures are there.

## What it guarantees

- A mandatory question answered "Nein" blocks the way forward (the backend would reject it as `MANDATORY_DECLINED`).
- Answers are kept in the browser (draft), so an accidental reload does not lose them.
- The idempotency key and signing time are created once per attempt and reused for every retry. A lost connection
  or a 5xx shows "Erneut versuchen"; if the first request had in fact been stored, the retry returns `replay: true`
  and no second consent is created. A changed answer or a 422 starts a new attempt with a new key.
- After a successful submission the result is remembered, so a reload shows the thank-you page.
- Template HTML is sanitised before display (no scripts, links, forms, images; inline styles stay).
- The signature is exported as a white-background PNG, 800 x 250, sent Base64 with `format: "image/png"`.

## Tests

```bash
npm test             # logic: answer rules, API client, storage, signature geometry, routes, staff helpers
```

Not covered by `npm test`: the screens. They were driven in Chromium against the mock (full flow, reload, lost response,
503, expired/unknown/submitted sessions, hostile markup, portrait layout), but that script is not part of the repo.

## Not done yet

- No staff login: anyone who can reach the page can start a session. The backend listens on 127.0.0.1 only.
- German only (all texts are in `src/strings.js` and the components).
- Templates cannot be uploaded here; use Swagger (`/swagger-ui.html`, `POST /form-versions`).
- The patient page links to the countersignature page, and the staff pages show patient names: without a login, anyone who can reach the page can read them. Do not expose the server beyond 127.0.0.1 before a login exists.
