// Who may see which page. The server decides for real (every call is checked there); this only keeps people
// from seeing menu entries and pages that would answer 403 anyway. No DOM, so it can be tested.

export const ROLES = ['ADMIN', 'STAFF', 'DOCTOR', 'AUDITOR'];

export const ROLE_LABEL = {
  ADMIN: 'Administration',
  STAFF: 'Station (Einwilligungen starten)',
  DOCTOR: 'Aufklärende Person (Gegenzeichnung)',
  AUDITOR: 'Revision (nur lesen)',
};

const ALL = null; // every signed-in user
const READERS = ['STAFF', 'DOCTOR', 'AUDITOR'];

/** Roles that may open a page; null = everybody who is signed in. */
export const ROUTE_ROLES = {
  start: ['STAFF'],
  consents: READERS,
  consent: READERS,
  countersign: ['DOCTOR'],
  sessions: ['STAFF', 'DOCTOR'],
  verify: READERS,
  admin: ['ADMIN'],
  adminVersion: ['ADMIN'],
  adminDelivery: ['ADMIN'],
  adminValidity: ['ADMIN'],
  adminWithdrawal: ['ADMIN'],
  adminUsers: ['ADMIN'],
  audit: ['ADMIN', 'AUDITOR'],
  account: ALL,
};

export function hasAnyRole(roles, wanted) {
  if (wanted === null || wanted === undefined) return true;
  return (roles ?? []).some((r) => wanted.includes(r));
}

export const canView = (routeName, roles) => hasAnyRole(roles, routeName in ROUTE_ROLES ? ROUTE_ROLES[routeName] : []);

/** Where somebody lands who opens the app without a page: the first thing they may do. */
export function homeHash(roles) {
  for (const [name, hash] of [['start', '#/'], ['consents', '#/consents'], ['audit', '#/audit'], ['admin', '#/admin'], ['account', '#/account']]) {
    if (canView(name, roles)) return hash;
  }
  return '#/account';
}

export const rolesText = (roles) => (roles ?? []).map((r) => ROLE_LABEL[r] ?? r).join(', ');

export const MIN_PASSWORD = 12;

/** The same rules as the server (which decides); returns a message or '' when fine. */
export function passwordProblem(pw, repeat, username = '') {
  if (!pw || pw.length < MIN_PASSWORD) return `Das Passwort braucht mindestens ${MIN_PASSWORD} Zeichen.`;
  if (pw.length > 128) return 'Das Passwort darf höchstens 128 Zeichen haben.';
  if (username && pw.toLowerCase().includes(username.toLowerCase())) return 'Das Passwort darf den Benutzernamen nicht enthalten.';
  if (new Set(pw).size < 5) return 'Das Passwort ist zu einfach.';
  if (repeat !== undefined && pw !== repeat) return 'Die beiden Passwörter sind nicht gleich.';
  return '';
}

export const OUTCOME = {
  SUCCESS: { label: 'Erfolg', tone: 'ok' },
  DENIED: { label: 'Abgelehnt', tone: 'bad' },
  FAILURE: { label: 'Fehler', tone: 'bad' },
};
export const outcomeInfo = (o) => OUTCOME[o] ?? { label: String(o ?? '—'), tone: 'none' };

/** Readable German text for the action names of the audit log; unknown names are shown as they are. */
export const ACTION_LABEL = {
  'auth.login': 'Anmeldung', 'auth.logout': 'Abmeldung', 'auth.password.change': 'Eigenes Passwort geändert',
  'tablet.form.view': 'Tablet: Formular geöffnet', 'tablet.submit': 'Tablet: Einwilligung abgegeben',
  'session.start': 'Sitzung gestartet', 'session.list': 'Sitzungen angesehen', 'session.cancel': 'Sitzung abgebrochen',
  'consent.list': 'Einwilligungen aufgelistet', 'consent.view': 'Einwilligung angesehen', 'consent.document.view': 'Einwilligung (Dokument) angesehen',
  'consent.fhir.view': 'FHIR-Ressource angesehen', 'consent.pdf.info': 'PDF-Informationen abgerufen', 'consent.pdf.download': 'PDF heruntergeladen',
  'consent.countersign': 'Gegenzeichnung', 'document.verify': 'PDF geprüft',
  'user.create': 'Benutzer angelegt', 'user.update': 'Benutzer geändert', 'user.password.reset': 'Passwort zurückgesetzt',
  'user.unlock': 'Benutzer entsperrt', 'user.bootstrap': 'Erster Administrator angelegt', 'user.list': 'Benutzer angesehen',
  'audit.view': 'Protokoll angesehen', 'access.unknown': 'Unbekannter Zugriff',
};
export const actionLabel = (a) => ACTION_LABEL[a] ?? a;

/** Value for the filter "from"/"to": a date from a date input at the start or end of that day in local time, as ISO. */
export function dayBoundary(dateText, end = false) {
  if (!dateText) return '';
  const d = new Date(`${dateText}T${end ? '23:59:59.999' : '00:00:00'}`);
  return Number.isNaN(d.getTime()) ? '' : d.toISOString();
}
