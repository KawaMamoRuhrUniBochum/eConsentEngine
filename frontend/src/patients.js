/** Helpers for the patient search in the hospital system (pure, so they can be tested). */

/** "Anna Müller" for the name field of a session. */
export function fullName(p) {
  return [p?.givenName, p?.familyName].map((x) => (x ?? '').trim()).filter(Boolean).join(' ');
}

/** 1980-02-29 -> 29.02.1980; anything else is shown as it is. */
export function germanDate(iso) {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso ?? '');
  return m ? `${m[3]}.${m[2]}.${m[1]}` : (iso ?? '');
}

/** 29.02.1980 or 1980-02-29 -> 1980-02-29, or null when it is not a real date. */
export function parseBirthDate(text) {
  const t = (text ?? '').trim();
  let y, m, d;
  let r = /^(\d{1,2})\.(\d{1,2})\.(\d{4})$/.exec(t);
  if (r) { d = +r[1]; m = +r[2]; y = +r[3]; } else if ((r = /^(\d{4})-(\d{2})-(\d{2})$/.exec(t))) { y = +r[1]; m = +r[2]; d = +r[3]; } else return null;
  const dt = new Date(Date.UTC(y, m - 1, d));
  if (dt.getUTCFullYear() !== y || dt.getUTCMonth() !== m - 1 || dt.getUTCDate() !== d) return null;
  return `${String(y).padStart(4, '0')}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
}

/** What may be sent: the case number alone, or the family name with the birth date. Returns {body} or {problem}. */
export function buildQuery({ caseNumber, familyName, givenName, birthDate }) {
  const c = (caseNumber ?? '').trim();
  if (c) return { body: { caseNumber: c } };
  const f = (familyName ?? '').trim();
  if (!f || !(birthDate ?? '').trim()) return { problem: 'Bitte Fallnummer eingeben – oder Nachname und Geburtsdatum.' };
  const iso = parseBirthDate(birthDate);
  if (!iso) return { problem: 'Das Geburtsdatum bitte als 29.02.1980 eingeben.' };
  const g = (givenName ?? '').trim();
  return { body: { familyName: f, ...(g ? { givenName: g } : {}), birthDate: iso } };
}

/** The date part of an ISO time ("2026-12-18T10:00:00Z" -> 18.12.2026). */
export function germanDateOf(isoTime) {
  return germanDate(String(isoTime ?? '').slice(0, 10));
}

const MODULE_STATE = { ACCEPTED: 'stimmt zu', WITHDRAWN: 'widerrufen', DECLINED: 'lehnt ab', MIXED: 'teilweise', NONE: 'nicht beantwortet' };

/**
 * The advice banner of the pre-check ("is there already a consent?") from the answer of POST /patients/consent-status.
 * Returns {tone: 'ok'|'warn'|'muted', text, modules: [{name, label, state}]}; advice only, it never blocks anything.
 */
export function describeConsentStatus(r) {
  if (!r) return null;
  if (!r.checked) return { tone: 'muted', text: r.message || 'Prüfung nicht möglich.', modules: [] };
  const where = r.target === 'gics' ? 'in gICS' : r.target === 'fhir' ? 'auf dem FHIR-Server' : 'im Zielsystem';
  const modules = (r.modules ?? []).map((m) => ({ ...m, label: MODULE_STATE[m.state] ?? m.state }));
  if (r.state === 'NONE') return { tone: 'ok', text: `Für diese Person liegt ${where} noch keine Einwilligung zu diesem Formular vor.`, modules };
  const when = germanDateOf(r.signedAt);
  const answers = `${r.accepted ?? 0} zugestimmt, ${r.declined ?? 0} abgelehnt${r.withdrawn ? `, ${r.withdrawn} widerrufen` : ''}`;
  if (r.state === 'INVALID') return { tone: 'ok', text: `Die vorhandene Einwilligung vom ${when} ist ${where} nicht mehr gültig (zum Beispiel vollständig widerrufen). Eine neue Einwilligung ist möglich.`, modules };
  if (r.state === 'WITHDRAWN') return { tone: 'ok', text: `Die Einwilligung wurde ${where} vollständig widerrufen. Eine neue Einwilligung ist möglich.`, modules };
  const from = r.viaOtherForm ? ' (über ein anderes Formular)' : when ? ` vom ${when}` : '';
  if (r.state === 'PARTLY_WITHDRAWN') return { tone: 'warn', text: `Es liegt ${where} eine Einwilligung${from} vor, die teilweise widerrufen wurde (${answers}). Bitte prüfen Sie, ob eine neue nötig ist.`, modules };
  return { tone: 'warn', text: `Es liegt ${where} bereits eine gültige Einwilligung${from} vor (${answers}). Bitte prüfen Sie, ob wirklich eine neue nötig ist.`, modules };
}
