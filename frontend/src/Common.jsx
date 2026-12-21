import { useAuth } from './authContext.js';
import { useEffect, useRef } from 'react';

export function Chip({ tone, children, testid }) {
  return <span className={`chip ${tone}`} data-testid={testid}>{children}</span>;
}

export function ErrorPanel({ info, onRetry }) {
  if (!info) return null;
  return (
    <div className="panel error" role="alert" data-testid="error-panel">
      <p>{info.text}</p>
      {info.items?.length > 0 && <ul>{info.items.map((i) => <li key={i}>{i}</li>)}</ul>}
      {info.retry && onRetry && <button type="button" className="btn" onClick={onRetry}>Erneut versuchen</button>}
    </div>
  );
}

/** A page title that takes the focus when the page appears, so screen readers announce the new page. */
export function PageTitle({ children, className = '' }) {
  const ref = useRef(null);
  useEffect(() => { ref.current?.focus({ preventScroll: true }); window.scrollTo(0, 0); }, []);
  return <h1 ref={ref} tabIndex={-1} className={`page-title ${className}`}>{children}</h1>;
}

const SAFE_FORMATS = new Set(['image/png', 'image/jpeg']);

/** A stored signature as an image. Other formats are not shown as images. */
export function SignatureImage({ sig, alt }) {
  if (!sig?.imageBase64 || !SAFE_FORMATS.has(sig.format)) return <span className="muted">Keine Unterschrift</span>;
  return <img className="sig-img" alt={alt} src={`data:${sig.format};base64,${sig.imageBase64}`} />;
}

/** Second menu of the admin pages. */
export function AdminNav({ current }) {
  const auth = useAuth();
  const items = [
    { href: '#/admin', name: 'forms', label: 'Formulare' },
    { href: '#/admin/validity', name: 'validity', label: 'Gültigkeiten (Katalog)' },
    { href: '#/admin/delivery', name: 'delivery', label: 'Zustellung' },
    { href: '#/admin/withdrawal', name: 'withdrawal', label: 'gICS-Widerruf' },
    { href: '#/admin/users', name: 'users', label: 'Benutzer' },
  ].filter((i) => !(i.name === 'users' && auth?.user.mode === 'oidc')); // with Keycloak the users are managed there
  return (
    <nav className="subnav no-print" aria-label="Administration">
      {items.map((i) => (
        <a key={i.name} href={i.href} aria-current={current === i.name ? 'page' : undefined} data-testid={`admin-nav-${i.name}`}>{i.label}</a>
      ))}
    </nav>
  );
}
