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
(real 1.7.b form text). Patient references ending in `EXPIRED`, `EVIL`, `FLAKY` or `DOWN` provoke failures,
see the header of `mock/server.mjs`.

## Use

1. Staff open `http://localhost:5173/`, pick the form version, enter the patient reference, institution and
   (optionally) the patient's name, press "Sitzung starten", then "Auf diesem Tablet öffnen".
   The patient link has the form `http://localhost:5173/#/s/<sessionId>`.
2. The patient reads the sections, answers every question Ja/Nein, checks the answers, writes name and signature.
3. The app sends one `POST /sessions/{id}/submission` with an idempotency key.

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
npm test             # logic: answer rules, API client, storage, signature geometry
```

Not covered by `npm test`: the screens. They were driven in Chromium against the mock (full flow, reload, lost response,
503, expired/unknown/submitted sessions, hostile markup, portrait layout), but that script is not part of the repo.

## Not done yet

- No staff login: anyone who can reach the page can start a session. The backend listens on 127.0.0.1 only.
- German only (all texts are in `src/strings.js` and the components).
- Staff cannot see consent status or upload templates here; use Swagger (`/swagger-ui.html`) for that.
