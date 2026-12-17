// A stand-in for the Spring backend, for developing and testing the tablet app without Java.
// Same paths, status codes and problem codes as the real API (see ApiExceptionHandler / SubmissionMapper).
// Start: npm run mock   (listens on http://localhost:8080 and allows the origin http://localhost:5173)
//
// Special patient references, to provoke failures:
//   Patient/EXPIRED  the session is already expired (410)
//   Patient/EVIL     one text block contains script, link and image markup, to check sanitising
//   Patient/FLAKY    the first submission request and the browser's own immediate retries (within 150 ms) are stored but the connection drops before any answer
//   Patient/DOWN     the first submission is answered with 503 and not stored
//   Patient/ATTN     the consent is stored with status FAILED_VALIDATION (needs attention, cannot be countersigned)
//   Patient/PDFFAIL  the PDF is not created on countersigning; the first request for it fails with 500, the next works
//   Patient/CSOUT   the first countersignature is answered with 503 and not stored
import http from 'node:http';
import { readFileSync } from 'node:fs';
import { createHash, randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const FORM = JSON.parse(readFileSync(join(here, 'form-1.7.b.json'), 'utf8'));

export function createMock({ origin = 'http://localhost:5173' } = {}) {
  const versions = [{ id: 'fv-1', templateKey: FORM.templateKey, status: 'ACTIVE', createdAt: new Date().toISOString() }];
  const sessions = new Map(); // id -> {formVersionId, patientRef, institutionName, expiresAt, consent, dropped}
  const log = { submissions: [], starts: [], countersigns: [] };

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

  function makeConsent(s, body) {
    const f = formFor(s);
    return {
      id: randomUUID(), key: body.idempotencyKey, sessionId: s.id, createdAt: new Date(),
      status: s.patientRef.endsWith('ATTN') ? 'FAILED_VALIDATION' : 'READY',
      signedAt: body.signedAt, signature: body.signature,
      narrativeHtml: f.blocks.map((b) => `${b.titleHtml}${b.textHtml}`).join(''),
      counter: null,
    };
  }
  const sha256 = (b) => createHash('sha256').update(b).digest('hex');
  const makePdf = (c) => Buffer.from(`%PDF-1.7\n% mock PDF for consent ${c.id} created ${new Date().toISOString()}\n%%EOF\n`, 'latin1');
  /** Ensures the PDF of a complete consent, like ConsentPdfService.ensure. */
  const ensurePdf = (c) => { if (!c.pdf) { const bytes = makePdf(c); c.pdf = { bytes, sha256: sha256(bytes), sealed: false, createdAt: new Date().toISOString() }; } return c.pdf; };
  const filePart = (buf, contentType) => {
    const m = /boundary=(?:"([^"]+)"|([^;]+))/.exec(contentType ?? '');
    if (!m) return null;
    const boundary = Buffer.from('--' + (m[1] ?? m[2]));
    const start = buf.indexOf(boundary);
    if (start < 0) return null;
    const headEnd = buf.indexOf(Buffer.from('\r\n\r\n'), start);
    if (headEnd < 0) return null;
    const end = buf.indexOf(Buffer.from('\r\n' + boundary.toString()), headEnd + 4);
    return buf.subarray(headEnd + 4, end < 0 ? buf.length : end);
  };
  const consentList = () => [...sessions.values()].filter((x) => x.consent).map((x) => ({ s: x, c: x.consent }));
  const workflow = (c) => (c.status !== 'READY' ? 'NEEDS_ATTENTION' : c.counter ? 'COMPLETE' : 'AWAITING_COUNTERSIGNATURE');
  const summary = ({ s, c }) => ({
    id: c.id, sessionId: s.id, patientRef: s.patientRef, patientName: s.patientName, institutionName: s.institutionName,
    templateKey: FORM.templateKey, status: c.status, workflowState: workflow(c), signedAt: c.signedAt,
    countersignedAt: c.counter?.signedAt ?? null, countersignerName: c.counter?.signerName ?? null,
  });
  const sessionState = (s) => (s.consent ? 'SUBMITTED' : s.cancelled ? 'CANCELLED' : Date.now() >= s.expiresAt.getTime() ? 'EXPIRED' : 'OPEN');
  const sessionSummary = (s) => ({
    sessionId: s.id, patientRef: s.patientRef, patientName: s.patientName, templateKey: FORM.templateKey,
    createdAt: s.createdAt.toISOString(), expiresAt: s.expiresAt.toISOString(), state: sessionState(s), consentId: s.consent?.id ?? null,
  });

  const server = http.createServer((req, res) => {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, { 'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS', 'Access-Control-Allow-Headers': '*' });
      return res.end();
    }
    const chunks = [];
    req.on('data', (c) => { chunks.push(c); });
    req.on('end', () => {
      const buf = Buffer.concat(chunks);
      const multipart = /^multipart\/form-data/.test(req.headers['content-type'] ?? '');
      const raw = multipart ? '' : buf.toString('utf8');
      let body = {};
      try { body = raw ? JSON.parse(raw) : {}; } catch { return problem(res, 400, 'Bad Request', 'Malformed JSON'); }
      const url = new URL(req.url, 'http://localhost');
      const path = url.pathname;
      let m;

      if (req.method === 'GET' && path === '/form-versions') return send(res, 200, versions);

      if (req.method === 'POST' && path === '/sessions') {
        const { formVersionId, patientRef, organizationRef, institutionName, patientName } = body;
        if (!versions.some((v) => v.id === formVersionId)) return problem(res, 404, 'Not Found', 'Unknown form version');
        if (!patientRef || !organizationRef || !institutionName) return problem(res, 400, 'Bad Request', 'patientRef, organizationRef and institutionName are required');
        const id = randomUUID();
        const expiresAt = new Date(Date.now() + (patientRef.endsWith('EXPIRED') ? -1000 : 60 * 60_000));
        sessions.set(id, { id, formVersionId, patientRef, patientName: patientName ?? '', institutionName, createdAt: new Date(), expiresAt, consent: null, dropped: false, cancelled: false });
        log.starts.push(body);
        return send(res, 201, { sessionId: id, formVersionId, expiresAt: expiresAt.toISOString() });
      }

      if ((m = /^\/sessions\/([^/]+)\/form$/.exec(path)) && req.method === 'GET') {
        const s = sessions.get(decodeURIComponent(m[1]));
        if (!s) return problem(res, 404, 'Not Found', 'Unknown session');
        if (s.cancelled) return problem(res, 409, 'Conflict', 'Session was cancelled');
        if (s.consent) return problem(res, 409, 'Conflict', 'The session has already been submitted');
        if (Date.now() >= s.expiresAt.getTime()) return problem(res, 410, 'Gone', 'The session has expired');
        return send(res, 200, formFor(s));
      }

      if ((m = /^\/sessions\/([^/]+)\/submission$/.exec(path)) && req.method === 'POST') {
        const s = sessions.get(decodeURIComponent(m[1]));
        if (!s) return problem(res, 404, 'Not Found', 'Unknown session');
        log.submissions.push(body);
        // FLAKY: the first request and the immediate automatic retries of the browser (a reset POST is retried silently) are stored but never answered
        if (s.patientRef.endsWith('FLAKY') && (s.lastDropAt === undefined || Date.now() - s.lastDropAt < 150)) {
          s.lastDropAt = Date.now();
          if (!s.consent && !validate(s, body).length) s.consent = makeConsent(s, body);
          return req.socket.destroy();
        }
        if (s.consent && s.consent.key === body.idempotencyKey) {
          return send(res, 200, { consentId: s.consent.id, status: s.consent.status, replay: true });
        }
        if (s.cancelled) return problem(res, 409, 'Conflict', 'Session was cancelled');
        if (s.consent) return problem(res, 409, 'Conflict', 'The session was submitted with another idempotency key');
        if (Date.now() >= s.expiresAt.getTime()) return problem(res, 410, 'Gone', 'The session has expired');
        if (!body.idempotencyKey) return problem(res, 400, 'Bad Request', 'idempotencyKey is required');
        if (s.patientRef.endsWith('DOWN') && !s.dropped) { s.dropped = true; return problem(res, 503, 'Service Unavailable', 'Try later'); }
        const problems = validate(s, body);
        if (problems.length) return problem(res, 422, 'Unprocessable Content', 'The submission is not complete or not valid', problems);
        s.consent = makeConsent(s, body);
        return send(res, 201, { consentId: s.consent.id, status: s.consent.status, replay: false });
      }

      if (req.method === 'GET' && path === '/consents') {
        const st = url.searchParams.get('state');
        const q = (url.searchParams.get('q') ?? '').trim().toLowerCase();
        const limit = Math.max(1, Math.min(Number(url.searchParams.get('limit') ?? 200), 1000));
        const out = consentList()
          .filter((x) => !st || workflow(x.c) === st)
          .filter((x) => !q || [x.c.id, x.s.patientRef, x.s.patientName].some((v) => (v ?? '').toLowerCase().includes(q)))
          .sort((a, b) => b.c.createdAt - a.c.createdAt).slice(0, limit).map(summary);
        return send(res, 200, out);
      }

      if ((m = /^\/consents\/([^/]+)\/(document|fhir|countersignature|pdf\/info|pdf)$/.exec(path))) {
        const hit = consentList().find((x) => x.c.id === decodeURIComponent(m[1]));
        if (!hit) return problem(res, 404, 'Not Found', `Consent not found: ${m[1]}`);
        const { s, c } = hit;
        if (req.method === 'GET' && m[2] === 'document') {
          return send(res, 200, {
            consent: summary(hit), messages: [], textHash: 'mockhash', narrativeHtml: c.narrativeHtml,
            patientSignature: c.signature ? { signerName: c.signature.signerName, function: null, format: c.signature.format, imageBase64: c.signature.imageBase64, signedAt: c.signedAt } : null,
            countersignature: c.counter ? { signerName: c.counter.signerName, function: c.counter.function, format: c.counter.format, imageBase64: c.counter.imageBase64, signedAt: c.counter.signedAt } : null,
          });
        }
        if (req.method === 'GET' && m[2] === 'pdf/info') {
          if (workflow(c) !== 'COMPLETE') return problem(res, 409, 'Conflict', 'The PDF is created when patient and informing person have both signed');
          if (s.patientRef.endsWith('PDFFAIL') && !c.pdf && !s.pdfTried) { s.pdfTried = true; return problem(res, 500, 'Internal Server Error', 'boom'); }
          const p = ensurePdf(c);
          return send(res, 200, { consentId: c.id, sha256: p.sha256, sealed: p.sealed, sealDescription: 'not sealed (no certificate configured)', createdAt: p.createdAt, size: p.bytes.length });
        }
        if (req.method === 'GET' && m[2] === 'pdf') {
          if (workflow(c) !== 'COMPLETE') return problem(res, 409, 'Conflict', 'The PDF is created when patient and informing person have both signed');
          if (s.patientRef.endsWith('PDFFAIL') && !c.pdf && !s.pdfTried) { s.pdfTried = true; return problem(res, 500, 'Internal Server Error', 'boom'); }
          const p = ensurePdf(c);
          res.writeHead(200, { 'Content-Type': 'application/pdf', 'Content-Disposition': `attachment; filename="Einwilligung-${c.id.slice(0, 8)}.pdf"`, 'X-Document-SHA256': p.sha256 });
          return res.end(p.bytes);
        }
        if (req.method === 'GET' && m[2] === 'fhir') {
          if (!/fhir\+json|\*\/\*/.test(req.headers.accept ?? '*/*')) return problem(res, 406, 'Not Acceptable', 'Only application/fhir+json');
          return send(res, 200, { resourceType: 'Consent', id: c.id, status: 'active' });
        }
        if (req.method === 'POST' && m[2] === 'countersignature') {
          if (s.patientRef.endsWith('CSOUT') && !s.csDropped) { s.csDropped = true; return problem(res, 503, 'Service Unavailable', 'Try later'); }
          if (!body.idempotencyKey?.trim()) return problem(res, 400, 'Bad Request', 'idempotencyKey is required');
          if (c.counter) {
            if (c.counter.key === body.idempotencyKey) return send(res, 200, { consentId: c.id, workflowState: 'COMPLETE', replay: true });
            return problem(res, 409, 'Conflict', `Consent was already countersigned: ${c.id}`);
          }
          if (c.status !== 'READY') return problem(res, 409, 'Conflict', `Only a consent that was built and validated can be countersigned (status ${c.status})`);
          const p = [];
          if (!body.signerName?.trim()) p.push({ code: 'SIGNER_NAME_MISSING', message: 'The name is empty' });
          if (!body.function?.trim()) p.push({ code: 'SIGNER_FUNCTION_MISSING', message: 'The function is empty' });
          if (!body.format?.trim()) p.push({ code: 'SIGNATURE_FORMAT_MISSING', message: 'The format is empty' });
          if (!body.imageBase64?.trim() || Buffer.from(body.imageBase64, 'base64').length === 0) p.push({ code: 'SIGNATURE_IMAGE_INVALID', message: 'The image is empty' });
          if (!body.signedAt) p.push({ code: 'SIGNED_AT_MISSING', message: 'No signing time' });
          else {
            if (Date.parse(body.signedAt) > Date.now() + 5 * 60_000) p.push({ code: 'SIGNED_AT_IN_FUTURE', message: 'in the future' });
            if (Date.parse(body.signedAt) < Date.parse(c.signedAt) - 5 * 60_000) p.push({ code: 'SIGNED_BEFORE_PATIENT', message: 'before the patient' });
          }
          if (p.length) return problem(res, 422, 'Unprocessable Content', 'The submission is not complete or not valid', p);
          c.counter = { key: body.idempotencyKey, signerName: body.signerName.trim(), function: body.function.trim(), format: body.format, imageBase64: body.imageBase64, signedAt: body.signedAt };
          log.countersigns.push(body);
          if (!s.patientRef.endsWith('PDFFAIL')) ensurePdf(c); // PDFFAIL: the PDF is created later, on request
          return send(res, 201, { consentId: c.id, workflowState: 'COMPLETE', replay: false });
        }
      }

      if (req.method === 'POST' && path === '/documents/verify') {
        const file = filePart(buf, req.headers['content-type']);
        if (!file || file.length === 0) return problem(res, 400, 'Bad Request', 'No file was sent');
        const hash = sha256(file);
        const hit = consentList().find((x) => x.c.pdf?.sha256 === hash);
        return send(res, 200, { known: Boolean(hit), sha256: hash, consentId: hit?.c.id ?? null, createdAt: hit?.c.pdf.createdAt ?? null, sealed: hit?.c.pdf.sealed ?? false });
      }

      if (req.method === 'GET' && path === '/sessions') {
        return send(res, 200, [...sessions.values()].sort((a, b) => b.createdAt - a.createdAt).map(sessionSummary));
      }
      if ((m = /^\/sessions\/([^/]+)\/cancel$/.exec(path)) && req.method === 'POST') {
        const s = sessions.get(decodeURIComponent(m[1]));
        if (!s) return problem(res, 404, 'Not Found', 'Unknown session');
        if (s.consent) return problem(res, 409, 'Conflict', 'Session already submitted, it cannot be cancelled');
        s.cancelled = true;
        return send(res, 200, sessionSummary(s));
      }

      if (req.method === 'GET' && path === '/__state') {
        return send(res, 200, { submissions: log.submissions, starts: log.starts, countersigns: log.countersigns, consents: [...sessions.values()].filter((x) => x.consent).length });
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
