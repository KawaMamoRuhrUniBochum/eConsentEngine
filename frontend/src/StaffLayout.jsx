import { useAuth } from './AuthGate.jsx';
import { canView } from './auth.js';
import { useLoad } from './useLoad.js';

const LINKS = [
  { href: '#/', name: 'start', label: 'Neue Einwilligung' },
  { href: '#/consents', name: 'consents', label: 'Einwilligungen', badge: true },
  { href: '#/sessions', name: 'sessions', label: 'Offene Sitzungen' },
  { href: '#/verify', name: 'verify', label: 'PDF prüfen' },
  { href: '#/audit', name: 'audit', label: 'Protokoll' },
  { href: '#/admin', name: 'admin', label: 'Administration' },
  { href: '#/settings', name: 'settings', label: 'Einstellungen' },
];

/** Menu on top of every staff page, with the number of consents that wait for the countersignature. */
export default function StaffLayout({ route, api, children }) {
  const auth = useAuth();
  const roles = auth?.user.roles ?? ['ADMIN', 'STAFF', 'DOCTOR', 'AUDITOR'];
  const showBadge = roles.includes('DOCTOR') || roles.includes('STAFF');
  const waiting = useLoad(() => (showBadge ? api.listConsents({ state: 'AWAITING_COUNTERSIGNATURE', limit: 1000 }) : Promise.resolve([])), [route.name, showBadge], 30000);
  const count = waiting.data?.length ?? 0;
  const current = route.name === 'consent' || route.name === 'countersign' ? 'consents'
    : route.name.startsWith('admin') ? 'admin' : route.name === 'account' ? 'account' : route.name;
  return (
    <>
      <nav className="topnav no-print" aria-label="Hauptmenü">
        <strong className="brand">Einwilligung</strong>
        <ul>
          {LINKS.filter((l) => canView(l.name, roles)).map((l) => (
            <li key={l.name}>
              <a href={l.href} aria-current={current === l.name ? 'page' : undefined} data-testid={`nav-${l.name}`}>
                {l.label}
                {l.badge && count > 0 && <span className="count" data-testid="nav-count" title="Warten auf Gegenzeichnung">{count}</span>}
              </a>
            </li>
          ))}
        </ul>
        {auth && (
          <div className="whoami" data-testid="whoami">
            <a href="#/account" aria-current={current === 'account' ? 'page' : undefined} title="Mein Konto" data-testid="nav-account">{auth.user.displayName}</a>
            {auth.user.mode !== 'off' && <button type="button" className="btn small" onClick={auth.logout} data-testid="logout">Abmelden</button>}
          </div>
        )}
      </nav>
      {auth?.user.mode === 'off' && (
        <p className="devbanner no-print" data-testid="auth-off-banner">Anmeldung ist abgeschaltet (econsent.auth.mode=off) – nur für die Entwicklung.</p>
      )}
      {children}
    </>
  );
}
