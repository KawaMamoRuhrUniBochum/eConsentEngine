// Logic of the admin pages without any DOM, so it can be tested.

export const VERSION_STATUS = {
  DRAFT: { label: 'Entwurf', tone: 'wait' },
  ACTIVE: { label: 'Aktiv', tone: 'ok' },
  RETIRED: { label: 'Außer Betrieb', tone: 'none' },
};
export const versionStatusInfo = (s) => VERSION_STATUS[s] ?? { label: String(s ?? '—'), tone: 'none' };

export const SOURCE = {
  CATALOG: { label: 'aus Katalog', tone: 'ok' },
  ENTERED: { label: 'eingetragen', tone: 'wait' },
  MISSING: { label: 'fehlt', tone: 'bad' },
};
export const sourceInfo = (s) => SOURCE[s] ?? { label: '—', tone: 'none' };

export const MAX_YEARS = 150;

/** Editable copy of the policy rows: numbers as text, so a half-typed value is not lost. */
export function toEditRows(policies) {
  return (policies ?? []).map((p) => ({
    code: p.code,
    display: p.display ?? '',
    modules: p.modules ?? [],
    source: p.source,
    years: p.durationYears == null ? '' : String(p.durationYears),
    inclusive: p.inclusiveEndDay == null ? true : Boolean(p.inclusiveEndDay),
    touched: false,
  }));
}

/** Error text for one row, or '' when the row is empty (missing) or fine. */
export function rowProblem(row) {
  const y = String(row.years ?? '').trim();
  if (y === '') return '';
  if (!/^\d+$/.test(y)) return 'Bitte eine ganze Zahl eingeben.';
  const n = Number(y);
  if (n < 1 || n > MAX_YEARS) return `Die Dauer muss zwischen 1 und ${MAX_YEARS} Jahren liegen.`;
  return '';
}

export const rowIsFilled = (row) => String(row.years ?? '').trim() !== '' && rowProblem(row) === '';

/** Rows that still need a validity period. */
export const missingRows = (rows) => rows.filter((r) => !rowIsFilled(r));

export const canActivate = (rows) => rows.length > 0 && missingRows(rows).length === 0;

/** Body of PUT /admin/form-versions/{id}/validity. Empty rows are sent as null/null so they stay MISSING. */
export function buildValidityRequest(rows) {
  return {
    rules: rows.map((r) => (rowIsFilled(r)
      ? { code: r.code, durationYears: Number(r.years), inclusiveEndDay: Boolean(r.inclusive) }
      : { code: r.code, durationYears: null, inclusiveEndDay: null })),
  };
}

/** Text for a policy with a duration, e.g. "30 Jahre, Endtag eingeschlossen". */
export function describeValidity(p) {
  if (p.durationYears == null) return 'fehlt';
  const y = p.durationYears === 1 ? '1 Jahr' : `${p.durationYears} Jahre`;
  return `${y}${p.inclusiveEndDay ? ', Endtag eingeschlossen' : ''}`;
}

/** Reads a rules file (same format as policy-validity-rules.json). Throws an Error with a German message. */
export function parseRulesFile(text) {
  let data;
  try { data = JSON.parse(text); } catch { throw new Error('Die Datei ist kein gültiges JSON.'); }
  if (!Array.isArray(data) || data.length === 0) throw new Error('Die Datei muss eine nicht leere Liste von Regeln enthalten.');
  const problems = [];
  const seen = new Set();
  const rules = data.map((r, i) => {
    const code = typeof r?.code === 'string' ? r.code.trim() : '';
    if (!code) problems.push(`Eintrag ${i + 1}: code fehlt`);
    if (seen.has(code)) problems.push(`Eintrag ${i + 1}: code ${code} kommt doppelt vor`);
    seen.add(code);
    if (!Number.isInteger(r?.durationYears) || r.durationYears < 1 || r.durationYears > MAX_YEARS) problems.push(`Eintrag ${i + 1} (${code}): durationYears ungültig`);
    if (typeof r?.inclusiveEndDay !== 'boolean') problems.push(`Eintrag ${i + 1} (${code}): inclusiveEndDay fehlt`);
    return { code, display: r?.display ?? null, durationYears: r?.durationYears, inclusiveEndDay: r?.inclusiveEndDay };
  });
  if (problems.length) throw new Error(problems.slice(0, 5).join('; ') + (problems.length > 5 ? ` … (${problems.length} Probleme)` : ''));
  return rules;
}

/** What the admin sees for a failed call. 422 from the admin endpoints carries {stage, message}. */
export function describeAdminError(e) {
  switch (e?.kind) {
    case 'network': return { text: 'Keine Verbindung zum Server. Ihre Eingaben sind noch vorhanden.', retry: true };
    case 'server': return { text: 'Der Server hat ein Problem gemeldet.', retry: true };
    case 'not_found': return { text: e.detail || 'Nicht gefunden.' };
    case 'conflict': return { text: e.detail || 'Der Vorgang ist in diesem Zustand nicht möglich.' };
    case 'bad_request': return { text: e.detail || 'Die Eingabe ist nicht gültig.' };
    case 'rejected': return {
      text: 'Die Prüfung ist fehlgeschlagen:',
      items: (e.problems ?? []).map((p) => (p.stage ? `${p.stage}: ${p.message}` : (p.message ?? String(p)))),
    };
    default: return { text: 'Es ist ein Fehler aufgetreten.' };
  }
}

/** Leftover placeholders in a template: what the hospital still has to fill in or decide. */
export const PLACEHOLDER_KINDS = {
  PLACEHOLDER: 'Platzhalter',
  CHOICE: 'Auswahl („falls zutreffend“)',
  RED: 'Rot markierter Text',
  NOTE: 'Hinweis im Text',
};
export const MIN_PLACEHOLDER_REASON = 10;

/** true when the reason is long enough (the server checks the same). */
export function placeholderReasonOk(text) { return (text ?? '').trim().length >= MIN_PLACEHOLDER_REASON; }

/** true when the server refused because of leftover placeholders (stage "placeholders"): the admin may confirm with a reason. */
export function isPlaceholderRejection(err) {
  return err?.kind === 'rejected' && (err.problems ?? []).some((p) => p?.stage === 'placeholders');
}

/** The finding lines of such a refusal (without the summary line). */
export function placeholderLines(err) {
  return (err?.problems ?? []).filter((p) => p?.stage === 'placeholders').map((p) => p.message).slice(1);
}

/** Findings grouped by place ("Modul X"), for display. */
export function groupPlaceholders(list) {
  const out = [];
  for (const f of list ?? []) {
    let g = out.find((x) => x.where === f.where);
    if (!g) { g = { where: f.where, items: [] }; out.push(g); }
    g.items.push(f);
  }
  return out;
}

/** Download of a text file in the browser. */
export function downloadText(filename, text, doc = document) {
  const url = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
  const a = doc.createElement('a');
  a.href = url;
  a.download = filename;
  doc.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export const DELIVERY_STATUS = {
  PENDING: { label: 'Wartet', tone: 'wait' },
  SENT: { label: 'Zugestellt', tone: 'ok' },
  FAILED: { label: 'Fehlgeschlagen', tone: 'bad' },
};
export const deliveryStatusInfo = (s) => DELIVERY_STATUS[s] ?? { label: String(s ?? '—'), tone: 'none' };

export const TARGET_LABEL = { none: 'Ausgeschaltet', fhir: 'FHIR-Server', gics: 'gICS' };
export const targetLabel = (t) => TARGET_LABEL[t] ?? String(t ?? '—');

/** One line for the "what happens next" column of a record. */
export function nextStep(r, maxAttempts) {
  if (r.status === 'SENT') return r.remoteRef || 'Zugestellt';
  if (r.status === 'FAILED') return 'Wartet auf Sie: Fehler beheben, dann „Erneut senden“';
  return r.attempts === 0 ? 'Wird gleich gesendet' : `Versuch ${r.attempts + 1} von ${maxAttempts}`;
}

/** Reads a gICS exchange format file chosen for the withdrawal templates. @throws Error with a message for the user */
export function parseTemplateFile(text) {
  let data;
  try { data = JSON.parse(text); } catch { throw new Error('Die Datei ist keine gültige JSON-Datei.'); }
  if (!data || typeof data !== 'object' || Array.isArray(data) || !Array.isArray(data.templatesConsentTemplate)) {
    throw new Error('Das ist keine Austauschformat-Datei aus gICS (es fehlt „templatesConsentTemplate“).');
  }
  if (!data.templatesConsentTemplate.some((t) => t?.type === 'REVOCATION')) {
    throw new Error('Die Datei enthält keine Vorlage vom Typ REVOCATION (Widerruf).');
  }
  return data;
}

export const WITHDRAWAL_SLOTS = [
  { slot: 'PARTIAL', title: 'Teilwiderruf', help: 'Wird verwendet, wenn die Patientin / der Patient nur einzelne Bereiche widerruft.' },
  { slot: 'FULL', title: 'Vollständiger Widerruf', help: 'Wird verwendet, wenn alles widerrufen wird. Ohne diese Vorlage wird auch dann die Vorlage für den Teilwiderruf genutzt.' },
];

/** Who signs a form: the choices for the admin and the short text for lists. */
export const SIGNER_ROLES = [
  { value: 'PATIENT', label: 'Die Patientin / der Patient selbst' },
  { value: 'GUARDIAN', label: 'Die Sorgeberechtigten (für ein Kind oder eine minderjährige Person)' },
];
export function isGuardianForm(v) { return v?.signerRole === 'GUARDIAN'; }

/** Reads one age field: '' is no limit (null), otherwise a whole number 0..120, else undefined (invalid). */
export function parseAgeField(text) {
  const s = String(text ?? '').trim();
  if (s === '') return null;
  if (!/^\d{1,3}$/.test(s)) return undefined;
  const n = Number(s);
  return n >= 0 && n <= 120 ? n : undefined;
}

/** {min, max} from the two fields, or {problem}. */
export function readAgeRange(minText, maxText) {
  const min = parseAgeField(minText), max = parseAgeField(maxText);
  if (min === undefined || max === undefined) return { problem: 'Das Alter muss eine ganze Zahl von 0 bis 120 sein, oder leer bleiben.' };
  if (min != null && max != null && min > max) return { problem: '„Ab“ darf nicht größer sein als „bis“.' };
  return { min, max };
}
