import { useLoad } from './useLoad.js';

const LINKS = [
  { href: '#/', name: 'start', label: 'Neue Einwilligung' },
  { href: '#/consents', name: 'consents', label: 'Einwilligungen', badge: true },
  { href: '#/sessions', name: 'sessions', label: 'Offene Sitzungen' },
  { href: '#/verify', name: 'verify', label: 'PDF prüfen' },
  { href: '#/admin', name: 'admin', label: 'Administration' },
  { href: '#/settings', name: 'settings', label: 'Einstellungen' },
];

/** Menu on top of every staff page, with the number of consents that wait for the countersignature. */
export default function StaffLayout({ route, api, children }) {
  const waiting = useLoad(() => api.listConsents({ state: 'AWAITING_COUNTERSIGNATURE', limit: 1000 }), [route.name], 30000);
  const count = waiting.data?.length ?? 0;
  const current = route.name === 'consent' || route.name === 'countersign' ? 'consents'
    : route.name.startsWith('admin') ? 'admin' : route.name;
  return (
    <>
      <nav className="topnav no-print" aria-label="Hauptmenü">
        <strong className="brand">Einwilligung</strong>
        <ul>
          {LINKS.map((l) => (
            <li key={l.name}>
              <a href={l.href} aria-current={current === l.name ? 'page' : undefined} data-testid={`nav-${l.name}`}>
                {l.label}
                {l.badge && count > 0 && <span className="count" data-testid="nav-count" title="Warten auf Gegenzeichnung">{count}</span>}
              </a>
            </li>
          ))}
        </ul>
      </nav>
      {children}
    </>
  );
}
