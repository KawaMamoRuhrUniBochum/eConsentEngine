// Logic of the staff pages without any DOM, so it can be tested.

/** "#/s/<id>" is the patient's tablet. The rest are staff pages. */
export function routeOf(hash) {
  const h = hash ?? '';
  let m = /^#\/s\/([^/?#]+)/.exec(h);
  if (m) return { name: 'patient', sessionId: decodeURIComponent(m[1]) };
  m = /^#\/consents\/([^/?#]+)\/countersign\/?$/.exec(h);
  if (m) return { name: 'countersign', id: decodeURIComponent(m[1]) };
  m = /^#\/consents\/([^/?#]+)\/?$/.exec(h);
  if (m) return { name: 'consent', id: decodeURIComponent(m[1]) };
  if (/^#\/consents\/?(\?.*)?$/.test(h)) return { name: 'consents' };
  if (/^#\/sessions\/?$/.test(h)) return { name: 'sessions' };
  if (/^#\/verify\/?$/.test(h)) return { name: 'verify' };
  m = /^#\/admin\/versions\/([^/?#]+)\/?$/.exec(h);
  if (m) return { name: 'adminVersion', id: decodeURIComponent(m[1]) };
  if (/^#\/admin\/validity\/?$/.test(h)) return { name: 'adminValidity' };
  if (/^#\/admin\/withdrawal\/?$/.test(h)) return { name: 'adminWithdrawal' };
  if (/^#\/admin\/delivery\/?$/.test(h)) return { name: 'adminDelivery' };
  if (/^#\/admin\/users\/?$/.test(h)) return { name: 'adminUsers' };
  if (/^#\/audit\/?(\?.*)?$/.test(h)) return { name: 'audit' };
  if (/^#\/account\/?$/.test(h)) return { name: 'account' };
  if (/^#\/admin\/?$/.test(h)) return { name: 'admin' };
  return { name: 'start' };
}

export const hashShort = (h) => (h ? `${h.slice(0, 16)} … ${h.slice(-8)}` : '—');

export const FUNCTIONS = ['Ärztin', 'Arzt', 'Studienpersonal', 'Pflegekraft'];
export const OTHER = '__other__';
export const MAX_NAME = 200;
export const MAX_FUNCTION = 100;

export const WORKFLOW = {
  AWAITING_COUNTERSIGNATURE: { label: 'Wartet auf Gegenzeichnung', tone: 'wait' },
  COMPLETE: { label: 'Vollständig', tone: 'ok' },
  NEEDS_ATTENTION: { label: 'Fehler – Prüfung nötig', tone: 'bad' },
};
export const workflowInfo = (state) => WORKFLOW[state] ?? { label: String(state ?? '—'), tone: 'wait' };

export const SESSION_STATE = {
  OPEN: { label: 'Offen', tone: 'wait' },
  EXPIRED: { label: 'Abgelaufen', tone: 'bad' },
  SUBMITTED: { label: 'Abgegeben', tone: 'ok' },
  CANCELLED: { label: 'Abgebrochen', tone: 'none' },
};
export const sessionStateInfo = (state) => SESSION_STATE[state] ?? { label: String(state ?? '—'), tone: 'none' };

export function formatDateTime(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? '—' : d.toLocaleString('de-DE', { dateStyle: 'medium', timeStyle: 'short' });
}

/** The function the select shows for a stored function text. */
export function functionChoice(fn) {
  if (!fn) return '';
  return FUNCTIONS.includes(fn) ? fn : OTHER;
}

export const countersignReady = ({ name, fn, signed }) => Boolean(name.trim() && fn.trim() && signed);

export function buildCountersign({ name, fn, signatureBase64, signedAt, idempotencyKey }) {
  return {
    idempotencyKey,
    signerName: name.trim(),
    function: fn.trim(),
    format: 'image/png',
    imageBase64: signatureBase64,
    signedAt,
  };
}

const PROBLEMS = {
  SIGNER_NAME_MISSING: 'Der Name fehlt.',
  SIGNER_FUNCTION_MISSING: 'Die Funktion fehlt.',
  SIGNATURE_FORMAT_MISSING: 'Das Unterschriftsformat fehlt.',
  SIGNATURE_IMAGE_INVALID: 'Die Unterschrift fehlt oder ist ungültig.',
  SIGNED_AT_MISSING: 'Die Uhrzeit der Unterschrift fehlt.',
  SIGNED_AT_IN_FUTURE: 'Die Uhrzeit der Unterschrift liegt in der Zukunft. Bitte die Uhr des Geräts prüfen.',
  SIGNED_BEFORE_PATIENT: 'Die Gegenzeichnung ist vor der Unterschrift der Patientin / des Patienten datiert. Bitte die Uhr des Geräts prüfen.',
};

/** What the staff member sees for a failed call. */
export function describeStaffError(e) {
  switch (e?.kind) {
    case 'network': return { text: 'Keine Verbindung zum Server. Ihre Eingaben sind noch vorhanden.', retry: true };
    case 'server': return { text: 'Der Server hat ein Problem gemeldet. Ihre Eingaben sind noch vorhanden.', retry: true };
    case 'unauthenticated': return { text: 'Bitte melden Sie sich an.' };
    case 'forbidden': return { text: 'Dafür fehlt Ihnen die Berechtigung.' };
    case 'csrf': return { text: 'Die Anfrage wurde aus Sicherheitsgründen abgelehnt. Bitte laden Sie die Seite neu.' };
    case 'locked': return { text: e.detail || 'Zu viele Fehlversuche. Bitte später erneut versuchen.' };
    case 'not_found': return { text: 'Nicht gefunden.' };
    case 'conflict': return { text: e.detail || 'Der Vorgang ist nicht mehr möglich (Konflikt).' };
    case 'bad_request': return { text: e.detail || 'Die Eingabe ist nicht gültig.' };
    case 'rejected': return { text: 'Die Gegenzeichnung wurde nicht angenommen:', items: (e.problems ?? []).map((p) => PROBLEMS[p.code] ?? p.message ?? p.code) };
    default: return { text: 'Es ist ein Fehler aufgetreten.' };
  }
}
