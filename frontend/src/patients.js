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
