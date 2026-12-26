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

// Login: createMock({ auth: 'local' }) behaves like econsent.auth.mode=local (cookie, CSRF token, roles, lockout, audit log).
// Default is auth 'off' (everybody is an administrator), so the older tests need no login.
// Test users (password in every case 'correct horse battery'): admin (ADMIN), staff (STAFF), doctor (DOCTOR),
// auditor (AUDITOR), multi (STAFF+DOCTOR), newbie (STAFF, must change the password at the first login).
export function createMock({ origin = 'http://localhost:5173', delivery = 'none', auth = 'off', patients = false, oidc = { authority: 'http://localhost:8180/realms/econsent', clientId: 'econsent-app', scope: 'openid profile' } } = {}) {
  const PW = 'correct horse battery';
  const mkUser = (username, displayName, roles, extra = {}) => ({ id: `u-${username}`, username, displayName, password: PW, roles, enabled: true, mustChangePassword: false, failedLogins: 0, lockedUntil: null, createdAt: new Date().toISOString(), lastLoginAt: null, ...extra });
  const users = new Map([
    ['admin', mkUser('admin', 'Admin Alice', ['ADMIN'])],
    ['staff', mkUser('staff', 'Station Sven', ['STAFF'])],
    ['doctor', mkUser('doctor', 'Dr. Dora Doktor', ['DOCTOR'])],
    ['auditor', mkUser('auditor', 'Revisor Rita', ['AUDITOR'])],
    ['multi', mkUser('multi', 'Multi Max', ['STAFF', 'DOCTOR'])],
    ['newbie', mkUser('newbie', 'Neu Nina', ['STAFF'], { mustChangePassword: true })],
  ]);
  const authSessions = new Map(); // token -> {userId, csrf}
  const audit = [];
  const RULES = [
    // method, regex, roles (null = public, '*' = any signed in)
    ['POST', /^\/auth\/login$/, null], ['POST', /^\/auth\/logout$/, '*'], ['GET', /^\/auth\/me$/, '*'], ['POST', /^\/auth\/password$/, '*'],
    ['GET', /^\/sessions\/[^/]+\/form$/, null], ['POST', /^\/sessions\/[^/]+\/submission$/, null],
    ['POST', /^\/sessions$/, ['STAFF']], ['GET', /^\/sessions$/, ['STAFF', 'DOCTOR']], ['POST', /^\/sessions\/[^/]+\/cancel$/, ['STAFF']],
    ['POST', /^\/consents\/[^/]+\/revocation$/, ['STAFF']],
    ['GET', /^\/patients\/config$/, ['STAFF']], ['POST', /^\/patients\/search$/, ['STAFF']], ['POST', /^\/patients\/consent-status$/, ['STAFF']],
    ['GET', /^\/form-versions$/, ['STAFF', 'DOCTOR', 'ADMIN']],
    ['GET', /^\/consents(\/[^/]+(\/(document|fhir|pdf|pdf\/info))?)?$/, ['STAFF', 'DOCTOR', 'AUDITOR']],
    ['POST', /^\/consents\/[^/]+\/countersignature$/, ['DOCTOR']], ['POST', /^\/documents\/verify$/, ['STAFF', 'DOCTOR', 'AUDITOR']],
    ['GET', /^\/admin\/audit$/, ['ADMIN', 'AUDITOR']],
  ];
  const adminOnly = /^\/admin\//;
  const decide = (method, path) => {
    for (const [m, re, roles] of RULES) if (m === method && re.test(path)) return roles;
    return adminOnly.test(path) ? ['ADMIN'] : undefined;
  };
  const logAudit = (actor, action, outcome, detail = '') => audit.push({ id: audit.length + 1, at: new Date().toISOString(), actor, roles: '', action, targetType: null, targetId: null, outcome, ip: '127.0.0.1', detail });
  const userDto = (u) => ({ id: u.id, username: u.username, displayName: u.displayName, roles: u.roles, enabled: u.enabled, mustChangePassword: u.mustChangePassword, locked: Boolean(u.lockedUntil && u.lockedUntil > Date.now()), failedLogins: u.failedLogins, createdAt: u.createdAt, lastLoginAt: u.lastLoginAt });
  const meDto = (u, csrf) => ({ username: u.username, displayName: u.displayName, roles: u.roles, csrfToken: csrf, mustChangePassword: u.mustChangePassword, mode: 'local' });

  const searches = []; // bodies of the patient searches, for the tests
  const precheckCalls = []; // bodies of the pre-check requests, for the tests
  const deliveryState = { target: delivery, down: false, records: new Map() };
  const versions = [{ id: 'fv-1', templateKey: FORM.templateKey, status: 'ACTIVE', createdAt: new Date().toISOString() }];
  // ---- admin state: every version also has policies/validity; the tablet list only shows ACTIVE ones ----
  const iso = () => new Date().toISOString();
  const catalog = new Map([
    ['2.16.840.1.113883.3.1937.777.24.5.3.2', { code: '2.16.840.1.113883.3.1937.777.24.5.3.2', display: 'IDAT erheben', durationYears: 30, inclusiveEndDay: true, updatedAt: iso() }],
    ['2.16.840.1.113883.3.1937.777.24.5.3.3', { code: '2.16.840.1.113883.3.1937.777.24.5.3.3', display: 'IDAT speichern, verarbeiten', durationYears: 30, inclusiveEndDay: true, updatedAt: iso() }],
  ]);
  const adminInfo = new Map(); // id -> {templateSha256, profileSha256, policies, activatedAt, createdFrom, templateText}
  adminInfo.set('fv-1', { templateSha256: 'a'.repeat(64), profileSha256: 'b'.repeat(64), activatedAt: versions[0].createdAt, createdFrom: null,
    policies: [{ code: '2.16.840.1.113883.3.1937.777.24.5.3.2', display: 'IDAT erheben', modules: ['PATDAT erheben'], durationYears: 30, inclusiveEndDay: true, source: 'CATALOG' }] });
  let nextVersion = 1;
  const withdrawalTemplates = new Map();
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
    const out = { sessionId: s.id, templateKey: FORM.templateKey, headerHtml: FORM.headerHtml, titleHtml: FORM.titleHtml, blocks };
    if (s.patientName) out.patientName = s.patientName;
    if (s.patientBirthDate) out.patientBirthDate = s.patientBirthDate;
    out.signatureDynamics = DYN;
    out.signerRole = s.guardianCount ? 'GUARDIAN' : 'PATIENT';
    if (s.guardianCount) out.guardianCount = s.guardianCount;
    if (s.revokesConsentId) {
      const orig = consentList().find((x) => x.c.id === s.revokesConsentId)?.c;
      out.revocation = { originalConsentId: s.revokesConsentId, originalSignedAt: orig?.signedAt ?? null, acceptedModuleKeys: acceptedKeysOf(orig) };
    }
    return out;
  }
  const acceptedKeysOf = (c) => Object.entries(c?.answers ?? {}).filter(([, v]) => v === 'YES').map(([k]) => k);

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
      else if (b.mandatory && a !== 'YES' && !s.revokesConsentId) out.push({ code: 'MANDATORY_DECLINED', moduleKey: b.moduleKey, message: `${b.moduleName} is mandatory` });
    }
    if (s.guardianCount === 2) {
      const a = body.signature, b = body.secondSignature;
      if (!b) out.push({ code: 'SECOND_SIGNATURE_MISSING', message: 'The second legal representative has not signed' });
      else {
        if (!b.signerName?.trim()) out.push({ code: 'SIGNER_NAME_MISSING', message: 'The signer name is empty' });
        if (!b.imageBase64 || Buffer.from(b.imageBase64, 'base64').length === 0) out.push({ code: 'SIGNATURE_IMAGE_INVALID', message: 'The signature image is empty' });
        if (a?.signerName && b.signerName && a.signerName.trim().toLowerCase() === b.signerName.trim().toLowerCase()) out.push({ code: 'SIGNERS_NOT_DIFFERENT', message: 'Both legal representatives have the same name' });
      }
    } else if (body.secondSignature) out.push({ code: 'SECOND_SIGNATURE_NOT_EXPECTED', message: 'This session expects only one signature' });
    if (s.revokesConsentId) {
      const orig = consentList().find((x) => x.c.id === s.revokesConsentId)?.c;
      const before = new Set(acceptedKeysOf(orig));
      let changed = false;
      for (const [k, a] of Object.entries(answers)) {
        if (a === 'YES' && !before.has(k)) out.push({ code: 'REVOCATION_GRANTS_NEW_CONSENT', moduleKey: k, message: 'A withdrawal cannot grant a new consent' });
        if (a === 'NO' && before.has(k)) changed = true;
      }
      if (!changed) out.push({ code: 'REVOCATION_CHANGES_NOTHING', message: 'Nothing is withdrawn' });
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

  const cleanSig = (x) => (x ? { ...x, dynamics: cleanDynamics(x.dynamics) } : x);
  const dynSummary = (x) => { const d = x?.dynamics; if (!d) return null; const { strokes, ...rest } = d; return rest; };
  function makeConsent(s, body) {
    const f = formFor(s);
    return {
      id: randomUUID(), key: body.idempotencyKey, sessionId: s.id, createdAt: new Date(),
      status: s.patientRef.endsWith('ATTN') ? 'FAILED_VALIDATION' : 'READY',
      signedAt: body.signedAt, signature: cleanSig(body.signature), secondSignature: cleanSig(body.secondSignature ?? null), answers: body.answers ?? {},
      narrativeHtml: f.blocks.map((b) => `${b.titleHtml}${b.textHtml}`).join(''),
      counter: null,
    };
  }
  // dynamic signature data (biometric): MOCK_DYNAMICS=pointer|pad|auto switches it on, like econsent.signature.dynamics.* in the backend
  let DYN_SOURCE = process.env.MOCK_DYNAMICS ?? '';
  const dynConfig = (src) => (src
    ? { enabled: true, source: src, notice: 'Bewegungsdaten der Unterschrift werden gespeichert (Test).', pressure: true, tilt: true, twist: true, contactSize: true, deviceInfo: true, coalesced: true }
    : { enabled: false, source: 'auto', notice: '', pressure: false, tilt: false, twist: false, contactSize: false, deviceInfo: false, coalesced: false });
  let DYN = dynConfig(DYN_SOURCE);
  const DEV_KEYS = ['userAgent', 'platform', 'screen', 'pixelRatio', 'padWidthPx', 'padHeightPx', 'timeZone', 'startedAt', 'endedAt', 'padVendor', 'padModel', 'padSerial', 'padFirmware', 'padResolution', 'padPressureLevels', 'padSampleRateHz'];
  /** Same rules as SignatureDynamicsPolicy in the backend: off drops it, bad data is dropped, the summary is computed again. */
  const cleanDynamics = (d) => {
    if (!DYN.enabled || !d || !Array.isArray(d.strokes) || d.strokes.length === 0) return null;
    if (!['pen', 'touch', 'mouse'].includes(d.pointerType)) return null;
    const pad = d.source === 'pad';
    if ((pad && DYN_SOURCE === 'pointer') || (!pad && DYN_SOURCE === 'pad')) return null;
    let n = 0, tMax = 0, pMax = 0, pFirst = null, pVar = false, tilt = false, twistVar = false, cVar = false, first = null;
    for (const st of d.strokes) {
      if (!Array.isArray(st) || st.length === 0) return null;
      for (const p of st) {
        if (!Array.isArray(p) || p.length !== 9 || p.some((v) => typeof v !== 'number' || !Number.isFinite(v))) return null;
        n++; tMax = Math.max(tMax, p[2]); pMax = Math.max(pMax, p[3]);
        if (first === null) { first = p; pFirst = p[3]; } else {
          if (Math.abs(p[3] - pFirst) > 1e-6) pVar = true;
          if (p[4] !== first[4] || p[5] !== first[5]) tilt = true;
          if (p[6] !== first[6]) twistVar = true;
          if (p[7] !== first[7] || p[8] !== first[8]) cVar = true;
        }
      }
    }
    if (n > 20000) return null;
    const stylus = d.pointerType === 'pen' || pad;
    const device = {};
    for (const [k, v] of Object.entries(d.device ?? {})) if (DEV_KEYS.includes(k) && !(k.startsWith('pad') && !pad)) device[k] = String(v).slice(0, 300);
    const out = { source: pad ? 'pad' : 'pointer-events', pointerType: d.pointerType, strokeCount: d.strokes.length, pointCount: n, durationMs: Math.round(tMax),
      samplesPerSecond: 0, pressure: stylus && pVar, tilt: stylus && tilt, twist: stylus && twistVar, contactSize: cVar, device, strokes: d.strokes };
    out.text = `Dynamische Unterschriftsdaten erfasst: ${pad ? 'Unterschriftenpad' : d.pointerType === 'pen' ? 'Stift' : d.pointerType === 'mouse' ? 'Maus' : 'Finger'}, ${out.strokeCount} Strich${out.strokeCount === 1 ? '' : 'e'}, ${n} Punkte`;
    out.sha256 = createHash('sha256').update(JSON.stringify(d.strokes)).digest('hex');
    return out;
  };
  const revocationHtmlOf = (s, c) => {
    const orig = consentList().find((x) => x.c.id === s.revokesConsentId)?.c;
    const before = acceptedKeysOf(orig);
    const gone = before.filter((k) => c.answers?.[k] !== 'YES');
    return `<p>Widerruf der Einwilligung Nr. ${s.revokesConsentId}: ${gone.length} von ${before.length} Bereichen widerrufen.</p>`;
  };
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
    revokesConsentId: s.revokesConsentId ?? null,
    revocationSessionId: revokingSession(c.id)?.id ?? null,
    revocationConsentId: revokingSession(c.id)?.consent?.id ?? null,
  });
  const revokingSession = (consentId) => [...sessions.values()].find((x) => x.revokesConsentId === consentId && !x.cancelled);
  const sessionState = (s) => (s.consent ? 'SUBMITTED' : s.cancelled ? 'CANCELLED' : Date.now() >= s.expiresAt.getTime() ? 'EXPIRED' : 'OPEN');
  const sessionSummary = (s) => ({
    sessionId: s.id, patientRef: s.patientRef, patientName: s.patientName, templateKey: FORM.templateKey,
    createdAt: s.createdAt.toISOString(), expiresAt: s.expiresAt.toISOString(), state: sessionState(s), consentId: s.consent?.id ?? null, revokesConsentId: s.revokesConsentId ?? null,
  });

  // leftover placeholders (the real scanner is in the Java service): text in brackets in any string of the template
  const placeholdersOf = (obj) => {
    const out = [];
    const walk = (n, where) => {
      if (typeof n === 'string') {
        const plain = n.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ');
        for (const m of plain.matchAll(/\[([^\[\]]{3,200})\]/g)) out.push({ kind: /falls zutreffend/i.test(m[1]) ? 'CHOICE' : 'PLACEHOLDER', where, text: `[${m[1].trim()}]` });
      } else if (Array.isArray(n)) n.forEach((c) => walk(c, where));
      else if (n && typeof n === 'object') for (const [k, c] of Object.entries(n)) { if (!['moduleKey', 'policyKey'].includes(k)) walk(c, n.name && !n.templatesConsentTemplate ? `Modul ${n.name}` : where); }
    };
    walk(obj, 'Vorlage');
    return out;
  };
  const placeholderProblems = (found) => [{ stage: 'placeholders', message: `${found.length} leftover placeholder(s). Confirm with a reason.` }, ...found.map((f) => ({ stage: 'placeholders', message: `${f.where}: ${f.text}` }))];
  const draftPlaceholders = (a) => { try { return placeholdersOf(JSON.parse(a.templateText ?? '')); } catch { return []; } };

  const adminDto = (v) => {
    const a = adminInfo.get(v.id);
    const missing = a.policies.filter((p) => p.durationYears == null).length;
    return { id: v.id, templateKey: v.templateKey, status: v.status, createdAt: v.createdAt, activatedAt: a.activatedAt ?? null, createdFrom: a.createdFrom,
      templateSha256: a.templateSha256, profileSha256: a.profileSha256, policies: a.policies, missingCount: missing,
      readyToActivate: v.status === 'DRAFT' && missing === 0 && a.policies.length > 0, legacyRules: false, minAgeYears: v.minAgeYears ?? null, maxAgeYears: v.maxAgeYears ?? null, signerRole: v.signerRole ?? 'PATIENT',
      placeholders: v.status === 'DRAFT' ? draftPlaceholders(a) : [], placeholderConfirmation: a.confirmation ?? null };
  };
  const parts = (buf, ct) => {
    const b = /boundary=(.+)$/.exec(ct ?? '')?.[1];
    const out = {};
    if (!b) return out;
    for (const chunk of buf.toString('utf8').split('--' + b)) {
      const name = /name="([^"]+)"/.exec(chunk)?.[1];
      const i = chunk.indexOf('\r\n\r\n');
      if (name && i >= 0) out[name] = chunk.slice(i + 4).replace(/\r\n$/, '');
    }
    return out;
  };

  function admin(req, res, buf, body, path, url) {
    let m;
    const find = (id) => versions.find((v) => v.id === id);
    if (req.method === 'GET' && path === '/admin/form-versions') return send(res, 200, [...versions].reverse().map(adminDto));
    // ---- gICS withdrawal templates: slots PARTIAL and FULL; a file may carry "mockUncovered": [policy keys] to simulate a coverage gap
    const wtInfo = (slot) => {
      const w = withdrawalTemplates.get(slot);
      if (!w) return { slot, uploaded: false, templateKey: null, moduleCount: 0, withdrawalModuleCount: 0, sha256: null, uploadedAt: null, uncovered: [], placeholders: [], placeholderConfirmation: null };
      return { slot, uploaded: true, templateKey: w.key, moduleCount: w.moduleCount, withdrawalModuleCount: w.withPolicies, sha256: w.sha256, uploadedAt: w.uploadedAt,
        uncovered: slot === 'PARTIAL' && w.uncovered.length ? [{ formVersionId: 'fv-1', templateKey: FORM.templateKey, policies: w.uncovered }] : [],
        placeholders: w.placeholders ?? [], placeholderConfirmation: w.confirmation ?? null };
    };
    if (req.method === 'GET' && path === '/admin/gics-withdrawal-templates') return send(res, 200, ['PARTIAL', 'FULL'].map(wtInfo));
    if ((m = /^\/admin\/gics-withdrawal-templates\/([A-Za-z]+)$/.exec(path))) {
      const slot = m[1].toUpperCase();
      if (slot !== 'PARTIAL' && slot !== 'FULL') return problem(res, 404, 'Not Found', 'Unknown withdrawal template slot: ' + m[1]);
      if (req.method === 'DELETE') {
        if (!withdrawalTemplates.delete(slot)) return problem(res, 404, 'Not Found', 'No withdrawal template in slot ' + slot);
        return send(res, 204);
      }
      if (req.method === 'PUT') {
        const t = (body?.templatesConsentTemplate ?? []).find((x) => x.type === 'REVOCATION');
        if (!t) return problem(res, 422, 'Unprocessable', 'x', [{ stage: 'template', message: 'the uploaded file has no template of type REVOCATION' }]);
        const mods = body.modulesConsentModule ?? [];
        const withPol = (t.modulesAssignedConsentModule ?? []).filter((r) => mods.some((mm) => `${mm.domainName};${mm.name};${mm.version}` === r.moduleKey && (mm.policiesAssignedConsentPolicy ?? []).length)).length;
        const found = placeholdersOf(body);
        const why = (url.searchParams.get('placeholderReason') ?? '').trim();
        if (found.length && why.length < 10) return problem(res, 422, 'Unprocessable', 'x', placeholderProblems(found));
        withdrawalTemplates.set(slot, { placeholders: found, confirmation: found.length ? { reason: why, by: 'mock', at: new Date().toISOString(), count: found.length } : null, key: `${t.domainName};${t.Name ?? t.name};${t.version}`, moduleCount: (t.modulesAssignedConsentModule ?? []).length, withPolicies: withPol,
          sha256: sha256(JSON.stringify(body)), uploadedAt: new Date().toISOString(), uncovered: body.mockUncovered ?? [] });
        return send(res, 200, wtInfo(slot));
      }
    }
    if ((m = /^\/admin\/form-versions\/([^/]+)$/.exec(path))) {
      const v = find(decodeURIComponent(m[1]));
      if (!v) return problem(res, 404, 'Not Found', 'Form version not found: ' + m[1]);
      if (req.method === 'GET') return send(res, 200, adminDto(v));
      if (req.method === 'DELETE') {
        if (v.status !== 'DRAFT') return problem(res, 409, 'Conflict', `Only a draft can be deleted (state ${v.status})`);
        versions.splice(versions.indexOf(v), 1);
        return send(res, 204);
      }
    }
    if (req.method === 'POST' && path === '/admin/form-drafts') {
      const f = parts(buf, req.headers['content-type']);
      if (!f.template || !f.profile) return problem(res, 422, 'Unprocessable', 'x', [{ stage: 'template', message: 'The template file is missing or empty' }]);
      let policies;
      try { policies = JSON.parse(f.template).mockPolicies; } catch { return problem(res, 422, 'Unprocessable', 'x', [{ stage: 'template', message: 'Not a readable exchange format definition: bad JSON' }]); }
      policies ??= [{ code: '2.16.840.1.113883.3.1937.777.24.5.3.2', label: 'IDAT erheben', modules: ['PATDAT erheben'] },
        { code: '2.16.840.1.113883.3.1937.777.24.5.3.99', label: 'Neue Policy', modules: ['Neues Modul'] }];
      const id = `fv-${++nextVersion}`;
      const rows = policies.map((p) => {
        const k = catalog.get(p.code);
        return { code: p.code, display: p.label, modules: p.modules ?? [], durationYears: k?.durationYears ?? null, inclusiveEndDay: k?.inclusiveEndDay ?? null, source: k ? 'CATALOG' : 'MISSING' };
      });
      const num = (x) => (x === undefined || x === '' ? null : Number(x));
      const lo = num(f.minAgeYears), hi = num(f.maxAgeYears);
      if ((lo != null && (!Number.isInteger(lo) || lo < 0 || lo > 120)) || (hi != null && (!Number.isInteger(hi) || hi < 0 || hi > 120)) || (lo != null && hi != null && lo > hi)) return problem(res, 400, 'Bad Request', 'minAgeYears must not be greater than maxAgeYears (0 to 120)');
      if (f.signerRole && !['PATIENT', 'GUARDIAN'].includes(f.signerRole)) return problem(res, 400, 'Bad Request', 'signerRole must be PATIENT or GUARDIAN');
      const v = { id, templateKey: FORM.templateKey, status: 'DRAFT', createdAt: iso(), minAgeYears: lo, maxAgeYears: hi, signerRole: f.signerRole ?? 'PATIENT' };
      versions.push(v);
      adminInfo.set(id, { templateSha256: sha256(Buffer.from(f.template)), profileSha256: sha256(Buffer.from(f.profile)), policies: rows, activatedAt: null, createdFrom: null, templateText: f.template });
      return send(res, 201, { version: adminDto(v), warnings: [] });
    }
    if ((m = /^\/admin\/form-versions\/([^/]+)\/signer-role$/.exec(path)) && req.method === 'PUT') {
      const v = find(decodeURIComponent(m[1]));
      if (!v) return problem(res, 404, 'Not Found', 'Form version not found: ' + m[1]);
      if (!['PATIENT', 'GUARDIAN'].includes(body.signerRole ?? 'PATIENT')) return problem(res, 400, 'Bad Request', 'signerRole must be PATIENT or GUARDIAN');
      v.signerRole = body.signerRole ?? 'PATIENT';
      return send(res, 200, adminDto(v));
    }
    if ((m = /^\/admin\/form-versions\/([^/]+)\/age-range$/.exec(path)) && req.method === 'PUT') {
      const v = find(decodeURIComponent(m[1]));
      if (!v) return problem(res, 404, 'Not Found', 'Form version not found: ' + m[1]);
      const lo = body.minAgeYears ?? null, hi = body.maxAgeYears ?? null;
      if ((lo != null && (!Number.isInteger(lo) || lo < 0 || lo > 120)) || (hi != null && (!Number.isInteger(hi) || hi < 0 || hi > 120)) || (lo != null && hi != null && lo > hi)) return problem(res, 400, 'Bad Request', 'minAgeYears must not be greater than maxAgeYears (0 to 120)');
      v.minAgeYears = lo; v.maxAgeYears = hi;
      return send(res, 200, adminDto(v));
    }
    if ((m = /^\/admin\/form-versions\/([^/]+)\/(validity|activate|retire|reactivate|copy|preview)$/.exec(path))) {
      const v = find(decodeURIComponent(m[1]));
      if (!v) return problem(res, 404, 'Not Found', 'Form version not found: ' + m[1]);
      const a = adminInfo.get(v.id);
      const action = m[2];
      if (action === 'validity' && req.method === 'PUT') {
        if (v.status !== 'DRAFT') return problem(res, 409, 'Conflict', 'The validity of a ' + v.status + ' version cannot be changed. Create a new draft from it.');
        for (const r of body.rules ?? []) {
          const p = a.policies.find((x) => x.code === r.code);
          if (!p) return problem(res, 400, 'Bad Request', `policy ${r.code} is not used by this template`);
          if (r.durationYears == null && r.inclusiveEndDay == null) { p.durationYears = null; p.inclusiveEndDay = null; p.source = 'MISSING'; continue; }
          if (!Number.isInteger(r.durationYears) || r.durationYears < 1 || r.durationYears > 150) return problem(res, 400, 'Bad Request', `${r.code}: durationYears must be between 1 and 150`);
          const k = catalog.get(r.code);
          Object.assign(p, { durationYears: r.durationYears, inclusiveEndDay: Boolean(r.inclusiveEndDay), source: k && k.durationYears === r.durationYears && k.inclusiveEndDay === Boolean(r.inclusiveEndDay) ? 'CATALOG' : 'ENTERED' });
        }
        return send(res, 200, adminDto(v));
      }
      if (action === 'activate' && req.method === 'POST') {
        if (v.status !== 'DRAFT') return problem(res, 409, 'Conflict', `Only a draft can be activated (state ${v.status})`);
        const missing = a.policies.filter((p) => p.durationYears == null);
        if (missing.length) return problem(res, 422, 'Unprocessable', 'x', missing.map((p) => ({ stage: 'validity', message: `No validity period for policy ${p.code} (${p.display})` })));
        const found = draftPlaceholders(a);
        const why = (body.placeholderReason ?? '').trim();
        if (found.length && why.length < 10) return problem(res, 422, 'Unprocessable', 'x', placeholderProblems(found));
        if (found.length) a.confirmation = { reason: why, by: 'mock', at: iso(), count: found.length };
        if ((a.templateText ?? '').includes('BROKEN')) return problem(res, 422, 'Unprocessable', 'x', [{ stage: 'dry run (all questions YES)', message: 'ERROR Consent.provision: boom' }]);
        v.status = 'ACTIVE';
        a.activatedAt = iso();
        if (body.rememberInCatalog !== false) for (const p of a.policies) if (p.source === 'ENTERED' && !catalog.has(p.code)) catalog.set(p.code, { code: p.code, display: p.display, durationYears: p.durationYears, inclusiveEndDay: p.inclusiveEndDay, updatedAt: iso() });
        if (body.retireOthers) for (const o of versions) if (o !== v && o.status === 'ACTIVE' && o.templateKey === v.templateKey) o.status = 'RETIRED';
        return send(res, 200, { version: adminDto(v), blocks: FORM.blocks.length, questions: FORM.blocks.filter((b) => b.type === 'QUESTION').length, dryRuns: ['all questions YES: valid', 'only mandatory questions YES: valid'], warnings: [] });
      }
      if (action === 'retire' && req.method === 'POST') {
        if (v.status === 'DRAFT') return problem(res, 409, 'Conflict', 'A draft cannot be retired, delete it instead');
        v.status = 'RETIRED';
        return send(res, 200, adminDto(v));
      }
      if (action === 'reactivate' && req.method === 'POST') {
        if (v.status !== 'RETIRED') return problem(res, 409, 'Conflict', `Only a retired version can be reactivated (state ${v.status})`);
        v.status = 'ACTIVE';
        return send(res, 200, adminDto(v));
      }
      if (action === 'copy' && req.method === 'POST') {
        const id = `fv-${++nextVersion}`;
        const c = { id, templateKey: v.templateKey, status: 'DRAFT', createdAt: iso(), minAgeYears: v.minAgeYears ?? null, maxAgeYears: v.maxAgeYears ?? null, signerRole: v.signerRole ?? 'PATIENT' };
        versions.push(c);
        adminInfo.set(id, { ...a, policies: a.policies.map((p) => ({ ...p, source: 'ENTERED' })), activatedAt: null, createdFrom: v.id });
        return send(res, 201, { version: adminDto(c), warnings: [] });
      }
      if (action === 'preview' && req.method === 'GET') {
        return send(res, 200, { sessionId: 'preview', templateKey: FORM.templateKey, headerHtml: FORM.headerHtml, titleHtml: FORM.titleHtml, blocks: FORM.blocks.slice(0, 3).map((b) => ({ ...b, titleHtml: b.titleHtml.replaceAll('{{institution}}', 'Musterklinik'), textHtml: b.textHtml.replaceAll('{{institution}}', 'Musterklinik') })) });
      }
    }
    if (path === '/admin/policy-validity') {
      if (req.method === 'GET') return send(res, 200, [...catalog.values()].sort((x, y) => x.code.localeCompare(y.code)));
      if (req.method === 'PUT') {
        if (!body.code?.trim()) return problem(res, 400, 'Bad Request', 'code is required');
        if (!Number.isInteger(body.durationYears) || body.durationYears < 1 || body.durationYears > 150) return problem(res, 400, 'Bad Request', `${body.code}: durationYears must be between 1 and 150`);
        const e = { code: body.code.trim(), display: body.display ?? null, durationYears: body.durationYears, inclusiveEndDay: Boolean(body.inclusiveEndDay), updatedAt: iso() };
        catalog.set(e.code, e);
        return send(res, 200, e);
      }
      if (req.method === 'DELETE') {
        const code = url.searchParams.get('code');
        if (!catalog.delete(code)) return problem(res, 404, 'Not Found', 'No catalog entry for policy code ' + code);
        return send(res, 204);
      }
    }
    if (path === '/admin/delivery' && req.method === 'GET') {
      const on = deliveryState.target !== 'none';
      const rows = [];
      if (on) {
        for (const { s: sess, c } of consentList()) {
          if (!c.counter) continue;
          let r = deliveryState.records.get(c.id);
          if (!r) {
            r = { status: 'PENDING', attempts: 0, lastError: null, lastAttemptAt: null, nextAttemptAt: null, sentAt: null, remoteRef: null, createdAt: Date.now() };
            deliveryState.records.set(c.id, r);
            r.attempts = 1;
            r.lastAttemptAt = iso();
            if (sess.patientRef.endsWith('DELFAIL')) { r.status = 'FAILED'; r.lastError = 'gICS refused the consent: Unknown template'; }
            else if (deliveryState.down) { r.status = 'PENDING'; r.lastError = 'The server cannot be reached (localhost): Connection refused'; r.nextAttemptAt = iso(); }
            else { r.status = 'SENT'; r.sentAt = iso(); r.remoteRef = deliveryState.target === 'gics' ? `gICS ${FORM.templateKey} / ${sess.patientRef}` : `Consent/${c.id}`; }
          }
          rows.push({ consentId: c.id, patientRef: sess.patientRef, patientName: sess.patientName, templateKey: FORM.templateKey, status: r.status, attempts: r.attempts, lastError: r.lastError, lastAttemptAt: r.lastAttemptAt, nextAttemptAt: r.nextAttemptAt, sentAt: r.sentAt, remoteRef: r.remoteRef, _created: r.createdAt });
        }
      }
      rows.sort((a, b) => b._created - a._created);
      const count = (st) => rows.filter((x) => x.status === st).length;
      return send(res, 200, { enabled: on, target: deliveryState.target, description: on ? (deliveryState.target === 'gics' ? 'gICS http://localhost:8080/gics/gicsService (addConsent, Teilnehmer-ID-Typ Pseudonym)' : 'FHIR-Server http://localhost:8090/fhir (Consent und PDF)') : 'Zustellung ausgeschaltet',
        pending: count('PENDING'), sent: count('SENT'), failed: count('FAILED'), maxAttempts: 8, records: rows.map(({ _created, ...x }) => x) });
    }
    if ((m = /^\/admin\/delivery\/([^/]+)\/retry$/.exec(path)) && req.method === 'POST') {
      if (deliveryState.target === 'none') return problem(res, 409, 'Conflict', 'Delivery is switched off (econsent.delivery.target=none)');
      const id = decodeURIComponent(m[1]);
      const r = deliveryState.records.get(id);
      if (!r) return problem(res, 404, 'Not Found', 'Consent not found: ' + id);
      if (r.status === 'SENT') return problem(res, 409, 'Conflict', 'This consent was already delivered');
      Object.assign(r, { status: 'SENT', attempts: r.attempts + 1, lastError: null, lastAttemptAt: iso(), sentAt: iso(), remoteRef: `gICS ${FORM.templateKey}` });
      const x = consentList().find((y) => y.c.id === id);
      return send(res, 200, { consentId: id, patientRef: x?.s.patientRef, patientName: x?.s.patientName, templateKey: FORM.templateKey, status: r.status, attempts: r.attempts, lastError: null, lastAttemptAt: r.lastAttemptAt, nextAttemptAt: null, sentAt: r.sentAt, remoteRef: r.remoteRef });
    }
    if (path === '/admin/delivery/test' && req.method === 'POST') {
      if (deliveryState.target === 'none') return problem(res, 409, 'Conflict', 'Delivery is switched off (econsent.delivery.target=none)');
      return send(res, 200, deliveryState.down ? { ok: false, message: 'The server cannot be reached (localhost): Connection refused' } : { ok: true, message: deliveryState.target === 'gics' ? 'gICS erreichbar (Dienstbeschreibung gefunden)' : 'FHIR-Server erreichbar (FHIR 4.0.1)' });
    }
    if (req.method === 'GET' && path === '/admin/policy-validity/export') return send(res, 200, [...catalog.values()].map(({ updatedAt, ...r }) => r));
    if (req.method === 'POST' && path === '/admin/policy-validity/import') {
      const codes = (body.rules ?? []).map((r) => r.code);
      if (new Set(codes).size !== codes.length) return problem(res, 400, 'Bad Request', 'Invalid policy validity rules: duplicate code');
      if (body.replace) catalog.clear();
      for (const r of body.rules ?? []) catalog.set(r.code, { ...r, updatedAt: iso() });
      return send(res, 200, { imported: codes.length, catalog: [...catalog.values()] });
    }
    return problem(res, 404, 'Not Found', `No route for ${req.method} ${path}`);
  }

  const server = http.createServer((req, res) => {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Access-Control-Allow-Credentials', 'true');
    res.setHeader('Vary', 'Origin');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, { 'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS', 'Access-Control-Allow-Headers': 'Content-Type, X-CSRF-Token, Authorization' });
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

      // ---- login (same behaviour as the Java RequestGate) ----
      const cookieToken = /(?:^|;\s*)econsent_session=([^;]+)/.exec(req.headers.cookie ?? '')?.[1];
      let actor = null;
      if (req.method === 'GET' && path === '/auth/config') return send(res, 200, { mode: auth, oidc: auth === 'oidc' ? oidc : null });
      if (auth === 'oidc') {
        // like the Java gate in oidc mode: Bearer token, no cookie, no CSRF; the test token is an unsigned JWT
        const bearer = /^Bearer (.+)$/.exec(req.headers.authorization ?? '')?.[1];
        let claims = null;
        try { claims = bearer ? JSON.parse(Buffer.from(bearer.split('.')[1], 'base64url').toString('utf8')) : null; } catch { claims = null; }
        if (claims && claims.exp && claims.exp * 1000 < Date.now()) claims = null;
        const rule = decide(req.method, path);
        if (path === '/admin/users' || path.startsWith('/admin/users/') || path === '/auth/password') return problem(res, 404, 'NOT_FOUND', 'Users are managed in Keycloak.');
        if (rule === undefined) return problem(res, 404, 'NOT_FOUND', 'No such endpoint.');
        if (rule !== null) {
          if (!claims) return send(res, 401, { status: 401, title: 'UNAUTHENTICATED', detail: 'Please sign in.', code: 'UNAUTHENTICATED' }, { 'Content-Type': 'application/problem+json' });
          actor = { username: claims.preferred_username, displayName: claims.name ?? claims.preferred_username, roles: (claims.realm_access?.roles ?? []).map((r) => r.toUpperCase()), mustChangePassword: false };
          if (rule !== '*' && !actor.roles.some((r) => rule.includes(r))) { logAudit(actor.username, path, 'DENIED', 'role missing'); return send(res, 403, { status: 403, title: 'FORBIDDEN', detail: 'Your role is not allowed to do this.', code: 'FORBIDDEN' }, { 'Content-Type': 'application/problem+json' }); }
          if (req.method === 'GET' && path === '/auth/me') return send(res, 200, { username: actor.username, displayName: actor.displayName, roles: actor.roles, csrfToken: null, mustChangePassword: false, mode: 'oidc' });
          if (req.method === 'POST' && path === '/auth/logout') { logAudit(actor.username, 'auth.logout', 'SUCCESS'); res.writeHead(204); return res.end(); }
          if (!path.startsWith('/auth/') && path !== '/admin/delivery') logAudit(actor.username, `${req.method} ${path}`.replace(/^GET \/consents$/, 'consent.list'), 'SUCCESS');
        }
      } else if (auth === 'off') {
        if (req.method === 'GET' && path === '/auth/me') return send(res, 200, { username: 'auth-off', displayName: 'Anmeldung aus', roles: ['ADMIN', 'STAFF', 'DOCTOR', 'AUDITOR'], csrfToken: null, mustChangePassword: false, mode: 'off' });
      } else {
        const rule = decide(req.method, path);
        const sess = cookieToken ? authSessions.get(cookieToken) : null;
        actor = sess ? users.get(sess.username.toLowerCase()) : null;
        if (actor && !actor.enabled) { authSessions.delete(cookieToken); actor = null; }
        if (rule === undefined) return problem(res, 404, 'NOT_FOUND', 'No such endpoint.');
        if (rule !== null) {
          if (!actor) { if (path !== '/auth/me') logAudit('anonymous', path, 'DENIED', 'not signed in'); return send(res, 401, { status: 401, title: 'UNAUTHENTICATED', detail: 'Please sign in.', code: 'UNAUTHENTICATED' }, { 'Content-Type': 'application/problem+json' }); }
          if (actor.mustChangePassword && !path.startsWith('/auth/')) return send(res, 403, { status: 403, title: 'PASSWORD_CHANGE_REQUIRED', detail: 'You must set a new password first.', code: 'PASSWORD_CHANGE_REQUIRED' }, { 'Content-Type': 'application/problem+json' });
          if (req.method !== 'GET' && req.headers['x-csrf-token'] !== sess.csrf) return send(res, 403, { status: 403, title: 'CSRF', detail: 'CSRF token missing or wrong.', code: 'CSRF' }, { 'Content-Type': 'application/problem+json' });
          if (rule !== '*' && !actor.roles.some((r) => rule.includes(r))) { logAudit(actor.username, path, 'DENIED', 'role missing'); return send(res, 403, { status: 403, title: 'FORBIDDEN', detail: 'Your role is not allowed to do this.', code: 'FORBIDDEN' }, { 'Content-Type': 'application/problem+json' }); }
          if (!path.startsWith('/auth/') && path !== '/admin/delivery') logAudit(actor.username, `${req.method} ${path}`.replace(/^GET \/consents$/, 'consent.list'), 'SUCCESS');
        }
        const authProblem = (status, code, detail) => send(res, status, { status, title: code, detail, code }, { 'Content-Type': 'application/problem+json' });
        if (req.method === 'POST' && path === '/auth/login') {
          const u = users.get(String(body.username ?? '').toLowerCase());
          if (!u) { logAudit(body.username ?? '', 'auth.login', 'DENIED', 'unknown user'); return authProblem(401, 'BAD_CREDENTIALS', 'User name or password is wrong.'); }
          if (u.lockedUntil && u.lockedUntil > Date.now()) return authProblem(429, 'LOCKED', 'Too many failed logins. Try again later or ask an administrator.');
          if (body.password !== u.password) {
            u.failedLogins += 1;
            if (u.failedLogins >= 3) { u.lockedUntil = Date.now() + 15 * 60_000; u.failedLogins = 0; }
            logAudit(u.username, 'auth.login', 'DENIED', 'wrong password');
            return authProblem(401, 'BAD_CREDENTIALS', 'User name or password is wrong.');
          }
          if (!u.enabled) return authProblem(403, 'DISABLED', 'This account is disabled.');
          u.failedLogins = 0; u.lockedUntil = null; u.lastLoginAt = new Date().toISOString();
          const token = randomUUID(); const csrf = randomUUID();
          authSessions.set(token, { username: u.username, csrf });
          logAudit(u.username, 'auth.login', 'SUCCESS');
          return send(res, 200, meDto(u, csrf), { 'Set-Cookie': `econsent_session=${token}; HttpOnly; SameSite=Strict; Path=/` });
        }
        if (req.method === 'POST' && path === '/auth/logout') {
          authSessions.delete(cookieToken); logAudit(actor.username, 'auth.logout', 'SUCCESS');
          res.writeHead(204, { 'Set-Cookie': 'econsent_session=; Max-Age=0; HttpOnly; SameSite=Strict; Path=/' }); return res.end();
        }
        if (req.method === 'GET' && path === '/auth/me') return send(res, 200, meDto(actor, sess.csrf));
        if (req.method === 'POST' && path === '/auth/password') {
          if (body.oldPassword !== actor.password) return authProblem(422, 'PASSWORD_POLICY', 'The current password is wrong.');
          if (!body.newPassword || body.newPassword.length < 12) return authProblem(422, 'PASSWORD_POLICY', 'The password needs at least 12 characters.');
          actor.password = body.newPassword; actor.mustChangePassword = false;
          for (const [t, x] of authSessions) if (x.username === actor.username && t !== cookieToken) authSessions.delete(t);
          logAudit(actor.username, 'auth.password.change', 'SUCCESS');
          res.writeHead(204); return res.end();
        }
        if (path === '/admin/users' || path.startsWith('/admin/users/')) {
          if (req.method === 'GET' && path === '/admin/users') return send(res, 200, [...users.values()].sort((a, b) => a.username.localeCompare(b.username)).map(userDto));
          if (req.method === 'POST' && path === '/admin/users') {
            const name = String(body.username ?? '').trim();
            if (!/^[A-Za-z0-9._@-]{3,64}$/.test(name)) return authProblem(409, 'CONFLICT', 'User name: 3-64 characters, letters, digits and . _ @ - only.');
            if (users.has(name.toLowerCase())) return authProblem(409, 'CONFLICT', `The user name is already taken: ${name}`);
            if (!body.password || body.password.length < 12) return authProblem(422, 'PASSWORD_POLICY', 'The password needs at least 12 characters.');
            const u = mkUser(name.toLowerCase(), body.displayName, body.roles ?? [], { password: body.password, mustChangePassword: body.mustChangePassword !== false });
            u.username = name; users.set(name.toLowerCase(), u); logAudit(actor.username, 'user.create', 'SUCCESS', name);
            return send(res, 201, userDto(u));
          }
          const um = /^\/admin\/users\/([^/]+)(\/password|\/unlock)?$/.exec(path);
          const target = um && [...users.values()].find((x) => x.id === um[1]);
          if (!target) return authProblem(409, 'CONFLICT', 'Unknown user.');
          if (req.method === 'PUT' && !um[2]) {
            const losesAdmin = target.enabled && target.roles.includes('ADMIN') && (body.enabled === false || !body.roles.includes('ADMIN'));
            if (losesAdmin && target.username === actor.username) return authProblem(409, 'CONFLICT', 'You cannot remove your own administrator rights or disable yourself.');
            target.displayName = body.displayName; target.roles = body.roles; target.enabled = body.enabled !== false;
            for (const [t, x] of authSessions) if (x.username === target.username) authSessions.delete(t);
            logAudit(actor.username, 'user.update', 'SUCCESS', target.username);
            return send(res, 200, userDto(target));
          }
          if (req.method === 'POST' && um[2] === '/password') {
            if (!body.password || body.password.length < 12) return authProblem(422, 'PASSWORD_POLICY', 'The password needs at least 12 characters.');
            target.password = body.password; target.mustChangePassword = true;
            for (const [t, x] of authSessions) if (x.username === target.username) authSessions.delete(t);
            logAudit(actor.username, 'user.password.reset', 'SUCCESS', target.username);
            res.writeHead(204); return res.end();
          }
          if (req.method === 'POST' && um[2] === '/unlock') { target.lockedUntil = null; target.failedLogins = 0; res.writeHead(204); return res.end(); }
        }
        if (req.method === 'GET' && path === '/admin/audit') {
          const q = url.searchParams;
          let list = [...audit].reverse();
          if (q.get('actor')) list = list.filter((e) => e.actor.toLowerCase() === q.get('actor').toLowerCase());
          if (q.get('outcome')) list = list.filter((e) => e.outcome === q.get('outcome'));
          if (q.get('action')) { const a = q.get('action'); list = list.filter((e) => (a.endsWith('*') ? e.action.startsWith(a.slice(0, -1)) : e.action === a)); }
          const offset = Number(q.get('offset') ?? 0); const limit = Number(q.get('limit') ?? 100);
          return send(res, 200, { total: list.length, limit, offset, entries: list.slice(offset, offset + limit) });
        }
      }

      // ---- patient lookup: a stand-in for the HL7/Mirth lookup of the Java server (createMock({ patients: true })) ----
      if (path === '/patients/config' && req.method === 'GET') return send(res, 200, { enabled: patients, source: patients ? 'HL7 v2 (MLLP) mirth.example:6661' : '' });
      if (path === '/patients/search' && req.method === 'POST') {
        if (!patients) return problem(res, 502, 'Bad Gateway', 'The patient lookup is not configured (econsent.patients.lookup)');
        const PATIENTS = [
          { patientId: '4711', caseNumber: 'V0001', familyName: 'Müller', givenName: 'Anna', birthDate: '1980-02-29', sex: 'F' },
          { patientId: '4712', caseNumber: 'V0002', familyName: 'Müller', givenName: 'Berta', birthDate: '1980-02-29', sex: 'F' },
          { patientId: '5001', caseNumber: 'V0003', familyName: 'Schmidt', givenName: 'Sven', birthDate: '1975-06-01', sex: 'M' },
        ];
        if (body.caseNumber === 'DOWN' || body.familyName === 'Down') return problem(res, 502, 'Bad Gateway', 'The hospital system cannot be reached (mirth.example:6661)');
        if (!body.caseNumber && !(body.familyName && body.birthDate)) return problem(res, 400, 'Bad Request', 'Enter the case number, or the family name together with the birth date');
        searches.push(body);
        const hits = PATIENTS.filter((p) => body.caseNumber ? p.caseNumber === body.caseNumber
          : p.familyName.toLowerCase() === body.familyName.toLowerCase() && p.birthDate === body.birthDate && (!body.givenName || p.givenName.toLowerCase() === body.givenName.toLowerCase()))
          .map((p) => ({ ...p, patientRef: 'Patient/' + p.patientId }));
        return send(res, 200, { patients: hits, truncated: false });
      }
      // ---- pre-check: what the delivery target (gICS) already holds. Patient/4711 valid, Patient/4712 invalid, Patient/DOWN unreachable, others none ----
      if (path === '/patients/consent-status' && req.method === 'POST') {
        if (!body.patientRef || !body.formVersionId) return problem(res, 400, 'Bad Request', 'patientRef and formVersionId are required');
        if (!versions.some((v) => v.id === body.formVersionId)) return problem(res, 404, 'Not Found', `Form version not found: ${body.formVersionId}`);
        precheckCalls.push(body);
        if (body.patientRef === 'Patient/DOWN') return send(res, 200, { checked: false, state: null, target: 'gics', message: 'Prüfung nicht möglich: gICS refused the connection' });
        if (body.patientRef === 'Patient/4711') return send(res, 200, { checked: true, state: 'VALID', target: 'gics', templateKey: FORM.templateKey, signedAt: '2026-12-18T10:00:00Z', qualityType: 'not_checked', accepted: 2, declined: 1, withdrawn: 0, modules: [{ name: 'PATDAT_erheben_speichern_nutzen', state: 'ACCEPTED' }, { name: 'BIOMAT_erheben', state: 'ACCEPTED' }] });
        if (body.patientRef === 'Patient/4713') return send(res, 200, { checked: true, state: 'PARTLY_WITHDRAWN', target: 'gics', templateKey: FORM.templateKey, signedAt: '2026-12-18T10:00:00Z', qualityType: 'not_checked', accepted: 1, declined: 0, withdrawn: 1, modules: [{ name: 'PATDAT_erheben_speichern_nutzen', state: 'ACCEPTED' }, { name: 'BIOMAT_erheben', state: 'WITHDRAWN' }] });
        if (body.patientRef === 'Patient/4712') return send(res, 200, { checked: true, state: 'INVALID', target: 'gics', templateKey: FORM.templateKey, signedAt: '2026-11-02T09:00:00Z', qualityType: 'invalidated', accepted: 3, declined: 0, withdrawn: 0 });
        return send(res, 200, { checked: true, state: 'NONE', target: 'gics', accepted: 0, declined: 0, withdrawn: 0, modules: [] });
      }
      if ((m = /^\/consents\/([^/]+)\/revocation$/.exec(path)) && req.method === 'POST') {
        const hit = consentList().find((x) => x.c.id === decodeURIComponent(m[1]));
        if (!hit) return problem(res, 404, 'Not Found', `Consent not found: ${m[1]}`);
        if (workflow(hit.c) !== 'COMPLETE') return problem(res, 409, 'Conflict', 'Only a complete consent can be withdrawn');
        if (revokingSession(hit.c.id)) return problem(res, 409, 'Conflict', 'This consent already has a withdrawal; cancel that session first if it is not needed');
        if (!acceptedKeysOf(hit.c).length) return problem(res, 409, 'Conflict', 'Nothing in this consent was agreed to, there is nothing to withdraw');
        const id = randomUUID();
        const expiresAt = new Date(Date.now() + 60 * 60_000);
        sessions.set(id, { id, formVersionId: hit.s.formVersionId, patientRef: hit.s.patientRef, patientName: hit.s.patientName, institutionName: hit.s.institutionName,
          createdAt: new Date(), expiresAt, consent: null, dropped: false, cancelled: false, revokesConsentId: hit.c.id });
        log.starts.push({ revokes: hit.c.id });
        return send(res, 201, { sessionId: id, formVersionId: hit.s.formVersionId, expiresAt: expiresAt.toISOString() });
      }
      if (req.method === 'GET' && path === '/form-versions') return send(res, 200, versions.filter((v) => v.status === 'ACTIVE'));

      if (req.method === 'POST' && path === '/sessions') {
        const { formVersionId, patientRef, organizationRef, institutionName, patientName, patientBirthDate, guardianCount } = body;
        if (patientBirthDate && !/^\d{4}-\d{2}-\d{2}$/.test(patientBirthDate)) return problem(res, 400, 'Bad Request', 'patientBirthDate must be a date like 1980-02-29');
        const fv = versions.find((v) => v.id === formVersionId);
        if (!fv) return problem(res, 404, 'Not Found', 'Unknown form version');
        if (fv.signerRole === 'GUARDIAN' && guardianCount !== 1 && guardianCount !== 2) return problem(res, 400, 'Bad Request', 'guardianCount (1 or 2) is required for a form signed by legal representatives: staff must say how many have custody');
        if (fv.signerRole !== 'GUARDIAN' && guardianCount != null) return problem(res, 400, 'Bad Request', 'guardianCount is only for a form signed by legal representatives');
        if (!patientRef || !organizationRef || !institutionName) return problem(res, 400, 'Bad Request', 'patientRef, organizationRef and institutionName are required');
        const id = randomUUID();
        const expiresAt = new Date(Date.now() + (patientRef.endsWith('EXPIRED') ? -1000 : 60 * 60_000));
        sessions.set(id, { id, formVersionId, patientRef, patientName: patientName ?? '', patientBirthDate: patientBirthDate || null, guardianCount: guardianCount ?? null, institutionName, createdAt: new Date(), expiresAt, consent: null, dropped: false, cancelled: false });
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
            consent: summary(hit), messages: [], textHash: 'mockhash', narrativeHtml: c.narrativeHtml, revocationHtml: s.revokesConsentId ? revocationHtmlOf(s, c) : null,
            patientSignature: c.signature ? { signerName: c.signature.signerName, function: null, format: c.signature.format, imageBase64: c.signature.imageBase64, signedAt: c.signedAt, dynamics: dynSummary(c.signature) } : null,
            guardianCount: s.guardianCount ?? null,
            secondSignature: c.secondSignature ? { signerName: c.secondSignature.signerName, function: null, format: c.secondSignature.format, imageBase64: c.secondSignature.imageBase64, signedAt: c.signedAt, dynamics: dynSummary(c.secondSignature) } : null,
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
          if (auth !== 'off' && actor) body.signerName = actor.displayName; // like the server: the signer is the signed-in person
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

      if (path.startsWith('/admin/')) return admin(req, res, buf, body, path, url);

      if (req.method === 'GET' && path === '/__state') {
        return send(res, 200, { submissions: log.submissions, starts: log.starts, countersigns: log.countersigns, consents: [...sessions.values()].filter((x) => x.consent).length });
      }
      return problem(res, 404, 'Not Found', `No route for ${req.method} ${path}`);
    });
  });

  return {
    server,
    log,
    audit,
    users,
    /** Test helper: a complete (countersigned) consent for the given patient. */
    searches,
    precheckCalls,
    seedComplete: (patientRef, patientName = '') => {
      const id = randomUUID();
      const sess = { id, formVersionId: 'fv-1', patientRef, patientName, institutionName: 'Test', createdAt: new Date(), expiresAt: new Date(Date.now() + 3600_000), consent: null, dropped: false, cancelled: false };
      sess.consent = makeConsent(sess, { idempotencyKey: id, signedAt: iso(), signature: {} });
      sess.consent.counter = { key: id, signerName: 'Dr. A', function: 'Arzt', format: 'image/png', imageBase64: 'AA==', signedAt: iso() };
      sessions.set(id, sess);
      return sess.consent.id;
    },
    /** Test helper: a consent the patient signed that still waits for the countersignature. */
    seedAwaiting: (patientRef, patientName = '') => {
      const id = randomUUID();
      const sess = { id, formVersionId: 'fv-1', patientRef, patientName, institutionName: 'Test', createdAt: new Date(), expiresAt: new Date(Date.now() + 3600_000), consent: null, dropped: false, cancelled: false };
      sess.consent = makeConsent(sess, { idempotencyKey: id, signedAt: iso(), signature: {} });
      sessions.set(id, sess);
      return sess.consent.id;
    },
    setDeliveryDown: (v) => { deliveryState.down = v; },
    /** Test helper: switch recording of dynamic signature data ('' = off, 'pointer' | 'pad' | 'auto'). */
    setDynamics: (src) => { DYN_SOURCE = src; DYN = dynConfig(src); },
    listen: (port = 8080) => new Promise((ok) => server.listen(port, '127.0.0.1', () => ok(server.address().port))),
    close: () => new Promise((ok) => { server.closeAllConnections?.(); server.close(ok); }),
  };
}

if (import.meta.url === `file://${process.argv[1]}` || process.argv[1]?.endsWith('server.mjs')) {
  const mock = createMock();
  mock.listen(Number(process.env.PORT ?? 8080)).then((p) => console.log(`Mock API on http://localhost:${p} (origin allowed: http://localhost:5173)`));
}
