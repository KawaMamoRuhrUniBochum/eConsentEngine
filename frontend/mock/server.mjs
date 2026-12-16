// A stand-in for the Spring backend, for developing and testing the tablet app without Java.
// Same paths, status codes and problem codes as the real API (see ApiExceptionHandler / SubmissionMapper).
// Start: npm run mock   (listens on http://localhost:8080 and allows the origin http://localhost:5173)
//
// Special patient references, to provoke failures:
//   Patient/EXPIRED  the session is already expired (410)
//   Patient/EVIL     one text block contains script, link and image markup, to check sanitising
//   Patient/FLAKY    the first two submission requests are stored but the connection drops before any answer
//   Patient/DOWN     the first submission is answered with 503 and not stored
import http from 'node:http';
import { readFileSync } from 'node:fs';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const FORM = JSON.parse(readFileSync(join(here, 'form-1.7.b.json'), 'utf8'));

export function createMock({ origin = 'http://localhost:5173' } = {}) {
  const versions = [{ id: 'fv-1', templateKey: FORM.templateKey, status: 'ACTIVE', createdAt: new Date().toISOString() }];
  const sessions = new Map(); // id -> {formVersionId, patientRef, institutionName, expiresAt, consent, dropped}
  const log = { submissions: [], starts: [] };

  const send = (res, status, body, extra = {}) => {
    const text = body === undefined ? '' : JSON.stringify(body);
    res.writeHead(status, { 'Content-Type': 'application/json', ...extra });
    res.end(text);
  };
  const problem = (res, status, title, detail, problems) =>
    send(res, status, { title, detail, status, ...(problems ? { problems } : {}) }, { 'Content-Type': 'application/problem+json' });

  function formFor(s) {
    const blocks = FORM.blocks.map((b, i) => {
      const fill = (h) => h.replaceAll('{{institution}}', s.institutionName);
      let textHtml = fill(b.textHtml);
      if (s.patientRef.endsWith('EVIL') && i === 1) {
        textHtml += '<script>window.__pwned=1</script><img src=x onerror="window.__pwned=2"><a href="https://evil.example" onclick="window.__pwned=3">Klick</a>'
          + '<div style="border:2px solid #000" onmouseover="window.__pwned=4">sicherer Text</div>';
      }
      return { ...b, titleHtml: fill(b.titleHtml), textHtml };
    });
    return { sessionId: s.id, templateKey: FORM.templateKey, headerHtml: FORM.headerHtml, titleHtml: FORM.titleHtml, blocks };
  }

  function validate(s, body) {
    const out = [];
    const f = formFor(s);
    const keys = new Map(f.blocks.map((b) => [b.moduleKey, b]));
    const answers = body.answers ?? {};
    for (const k of Object.keys(answers)) {
      if (!keys.has(k)) out.push({ code: 'UNKNOWN_QUESTION', moduleKey: k, message: 'The form has no module with this key' });
      else if (keys.get(k).type !== 'QUESTION') out.push({ code: 'ANSWER_FOR_INFO_BLOCK', moduleKey: k, message: 'This block is information only' });
    }
    for (const b of f.blocks.filter((x) => x.type === 'QUESTION')) {
      const a = answers[b.moduleKey];
      if (a !== 'YES' && a !== 'NO') out.push({ code: 'MISSING_ANSWER', moduleKey: b.moduleKey, message: `No answer for ${b.moduleName}` });
      else if (b.mandatory && a !== 'YES') out.push({ code: 'MANDATORY_DECLINED', moduleKey: b.moduleKey, message: `${b.moduleName} is mandatory` });
    }
    const sig = body.signature;
    if (!sig) out.push({ code: 'SIGNATURE_MISSING', message: 'No signature' });
    else {
      if (!sig.signerName?.trim()) out.push({ code: 'SIGNER_NAME_MISSING', message: 'The signer name is empty' });
      if (!sig.format?.trim()) out.push({ code: 'SIGNATURE_FORMAT_MISSING', message: 'The signature format is empty' });
      if (!sig.imageBase64?.trim() || Buffer.from(sig.imageBase64, 'base64').length === 0) out.push({ code: 'SIGNATURE_IMAGE_INVALID', message: 'The signature image is empty' });
    }
    if (!body.signedAt) out.push({ code: 'SIGNED_AT_MISSING', message: 'No signing time' });
    else if (Date.parse(body.signedAt) > Date.now() + 5 * 60_000) out.push({ code: 'SIGNED_AT_IN_FUTURE', message: 'The signing time is in the future' });
    return out;
  }

  const server = http.createServer((req, res) => {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, { 'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS', 'Access-Control-Allow-Headers': '*' });
      return res.end();
    }
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      let body = {};
      try { body = raw ? JSON.parse(raw) : {}; } catch { return problem(res, 400, 'Bad Request', 'Malformed JSON'); }
      const url = new URL(req.url, 'http://localhost');
      const path = url.pathname;
      let m;

      if (req.method === 'GET' && path === '/form-versions') return send(res, 200, versions);

      if (req.method === 'POST' && path === '/sessions') {
        const { formVersionId, patientRef, organizationRef, institutionName } = body;
        if (!versions.some((v) => v.id === formVersionId)) return problem(res, 404, 'Not Found', 'Unknown form version');
        if (!patientRef || !organizationRef || !institutionName) return problem(res, 400, 'Bad Request', 'patientRef, organizationRef and institutionName are required');
        const id = randomUUID();
        const expiresAt = new Date(Date.now() + (patientRef.endsWith('EXPIRED') ? -1000 : 60 * 60_000));
        sessions.set(id, { id, formVersionId, patientRef, institutionName, expiresAt, consent: null, dropped: false });
        log.starts.push(body);
        return send(res, 201, { sessionId: id, formVersionId, expiresAt: expiresAt.toISOString() });
      }

      if ((m = /^\/sessions\/([^/]+)\/form$/.exec(path)) && req.method === 'GET') {
        const s = sessions.get(decodeURIComponent(m[1]));
        if (!s) return problem(res, 404, 'Not Found', 'Unknown session');
        if (s.consent) return problem(res, 409, 'Conflict', 'The session has already been submitted');
        if (Date.now() >= s.expiresAt.getTime()) return problem(res, 410, 'Gone', 'The session has expired');
        return send(res, 200, formFor(s));
      }

      if ((m = /^\/sessions\/([^/]+)\/submission$/.exec(path)) && req.method === 'POST') {
        const s = sessions.get(decodeURIComponent(m[1]));
        if (!s) return problem(res, 404, 'Not Found', 'Unknown session');
        log.submissions.push(body);
        // FLAKY: the first two requests (the browser silently retries a reset POST once) are stored but never answered
        if (s.patientRef.endsWith('FLAKY') && (s.drops ?? 0) < 2) {
          s.drops = (s.drops ?? 0) + 1;
          if (!s.consent && !validate(s, body).length) s.consent = { id: randomUUID(), key: body.idempotencyKey };
          return req.socket.destroy();
        }
        if (s.consent && s.consent.key === body.idempotencyKey) {
          return send(res, 200, { consentId: s.consent.id, status: 'READY', replay: true });
        }
        if (s.consent) return problem(res, 409, 'Conflict', 'The session was submitted with another idempotency key');
        if (Date.now() >= s.expiresAt.getTime()) return problem(res, 410, 'Gone', 'The session has expired');
        if (!body.idempotencyKey) return problem(res, 400, 'Bad Request', 'idempotencyKey is required');
        if (s.patientRef.endsWith('DOWN') && !s.dropped) { s.dropped = true; return problem(res, 503, 'Service Unavailable', 'Try later'); }
        const problems = validate(s, body);
        if (problems.length) return problem(res, 422, 'Unprocessable Content', 'The submission is not complete or not valid', problems);
        s.consent = { id: randomUUID(), key: body.idempotencyKey };
        return send(res, 201, { consentId: s.consent.id, status: 'READY', replay: false });
      }

      if (req.method === 'GET' && path === '/__state') {
        return send(res, 200, { submissions: log.submissions, starts: log.starts, consents: [...sessions.values()].filter((x) => x.consent).length });
      }
      return problem(res, 404, 'Not Found', `No route for ${req.method} ${path}`);
    });
  });

  return {
    server,
    log,
    listen: (port = 8080) => new Promise((ok) => server.listen(port, '127.0.0.1', () => ok(server.address().port))),
    close: () => new Promise((ok) => { server.closeAllConnections?.(); server.close(ok); }),
  };
}

if (import.meta.url === `file://${process.argv[1]}` || process.argv[1]?.endsWith('server.mjs')) {
  const mock = createMock();
  mock.listen(Number(process.env.PORT ?? 8080)).then((p) => console.log(`Mock API on http://localhost:${p} (origin allowed: http://localhost:5173)`));
}
