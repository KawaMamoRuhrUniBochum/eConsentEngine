import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AuthContext, useAuth } from './authContext.js';
import { PageTitle } from './Common.jsx';
import { MIN_PASSWORD, passwordProblem, rolesText } from './auth.js';
import { createOidc } from './oidc.js';
import { describeStaffError } from './staff.js';

export { useAuth, useCan } from './authContext.js';

/**
 * Asks the server who is signed in. Not signed in -> login page; a new password is required -> that page; otherwise the app.
 * The patient's tablet does not use this component (it has no login, only its session link).
 */
export default function AuthGate({ api, children, makeOidc = createOidc }) {
  const [state, setState] = useState({ status: 'loading', user: null, notice: '', error: null });
  const oidcRef = useRef(null); // set when the server runs with econsent.auth.mode=oidc

  const refresh = useCallback(async () => {
    try {
      const user = await api.me();
      setState({ status: 'in', user, notice: '', error: null });
    } catch (e) {
      if (e?.kind === 'unauthenticated') {
        const had = oidcRef.current?.hasSession();
        oidcRef.current?.forget();
        setState({ status: 'out', user: null, notice: had ? 'Keycloak hat Sie angemeldet, aber das Backend hat das Token abgelehnt. Die Ursache steht im Backend-Log ("Keycloak token refused").' : '', error: null });
      } else setState({ status: 'error', user: null, notice: '', error: e });
    }
  }, [api]);

  useEffect(() => {
    api.setOnUnauthorized(() => {
      oidcRef.current?.forget();
      setState({ status: 'out', user: null, notice: 'Ihre Sitzung ist abgelaufen. Bitte melden Sie sich erneut an.', error: null });
    });
    (async () => {
      let cfg;
      try {
        cfg = await api.getAuthConfig();
      } catch (e) {
        setState({ status: 'error', user: null, notice: '', error: e });
        return;
      }
      if (cfg?.mode === 'oidc' && cfg.oidc) {
        const oidc = makeOidc(cfg.oidc);
        oidcRef.current = oidc;
        api.setTokenProvider(() => oidc.getAccessToken());
        try {
          await oidc.handleCallback();
        } catch (e) {
          setState({ status: 'out', user: null, notice: e.message, error: null });
          return;
        }
        if (!oidc.hasSession()) {
          setState({ status: 'out', user: null, notice: '', error: null });
          return;
        }
      }
      await refresh();
    })();
    return () => api.setOnUnauthorized(null);
  }, [api, refresh, makeOidc]);

  const logout = useCallback(async () => {
    if (oidcRef.current) {
      await oidcRef.current.logout(); // leaves for Keycloak and comes back to the login page
      setState({ status: 'out', user: null, notice: 'Sie wurden abgemeldet.', error: null });
      return;
    }
    try { await api.logout(); } catch { /* the cookie is gone or the server is away: show the login either way */ }
    setState({ status: 'out', user: null, notice: 'Sie wurden abgemeldet.', error: null });
  }, [api]);

  const value = useMemo(() => (state.user ? { user: state.user, logout, refresh } : null), [state.user, logout, refresh]);

  if (state.status === 'loading') return <main className="page"><p role="status">Wird geladen …</p></main>;
  if (state.status === 'error') {
    return (
      <main className="page staffpage">
        <div className="panel error" role="alert" data-testid="staff-load-error">
          <p>Der Server ist nicht erreichbar oder antwortet nicht ({state.error?.kind ?? 'error'}).</p>
          <p className="muted">Läuft das Backend? Die Seite muss über http://localhost:5173 geöffnet sein (CORS).</p>
          <button type="button" className="btn" onClick={refresh}>Erneut versuchen</button>
        </div>
      </main>
    );
  }
  if (state.status === 'out' && oidcRef.current) {
    return <KeycloakLogin oidc={oidcRef.current} notice={state.notice} />;
  }
  if (state.status === 'out') {
    return <Login api={api} notice={state.notice} onDone={(user) => setState({ status: 'in', user, notice: '', error: null })} />;
  }
  if (state.user.mustChangePassword) {
    return (
      <main className="page staffpage">
        <PageTitle>Neues Passwort festlegen</PageTitle>
        <p>Hallo {state.user.displayName}. Bitte legen Sie jetzt ein eigenes Passwort fest, bevor Sie weiterarbeiten.</p>
        <PasswordForm api={api} username={state.user.username} onDone={refresh} />
        <p><button type="button" className="btn link" onClick={logout}>Abmelden</button></p>
      </main>
    );
  }
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

function KeycloakLogin({ oidc, notice }) {
  const [error, setError] = useState('');
  const go = async () => {
    setError('');
    try { await oidc.login(); } catch (e) { setError(e.message || 'Keycloak ist nicht erreichbar.'); }
  };
  return (
    <main className="page staffpage login" data-testid="login-page">
      <PageTitle>Anmelden</PageTitle>
      {notice && <p role="status" className="muted" data-testid="login-notice">{notice}</p>}
      <div className="panel">
        <p>Die Anmeldung erfolgt über Keycloak (Single Sign-on).</p>
        {error && <p className="warn" role="alert" data-testid="login-error">{error}</p>}
        <button type="button" className="btn primary" onClick={go} data-testid="login-keycloak">Mit Keycloak anmelden</button>
      </div>
    </main>
  );
}

function Login({ api, notice, onDone }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const submit = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      const user = await api.login(username.trim(), password);
      setPassword('');
      onDone(user);
    } catch (err) {
      if (err?.kind === 'network') setError('Keine Verbindung zum Server.');
      else if (err?.kind === 'unauthenticated' || err?.kind === 'locked' || err?.kind === 'forbidden') setError(err.detail || 'Anmeldung nicht möglich.');
      else setError('Die Anmeldung ist fehlgeschlagen.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="page staffpage login" data-testid="login-page">
      <PageTitle>Anmelden</PageTitle>
      {notice && <p role="status" className="muted" data-testid="login-notice">{notice}</p>}
      <form className="panel" onSubmit={submit}>
        <label className="field"><span>Benutzername</span>
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" autoCapitalize="none" required data-testid="login-user" />
        </label>
        <label className="field"><span>Passwort</span>
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required data-testid="login-pass" />
        </label>
        {error && <p className="warn" role="alert" data-testid="login-error">{error}</p>}
        <button type="submit" className="btn primary" disabled={busy || !username.trim() || !password} data-testid="login-submit">
          {busy ? 'Wird geprüft …' : 'Anmelden'}
        </button>
      </form>
    </main>
  );
}

/** Own password: old one, new one twice. The server checks the rules again and may refuse. */
export function PasswordForm({ api, username, onDone }) {
  const [oldPw, setOldPw] = useState('');
  const [pw, setPw] = useState('');
  const [again, setAgain] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [saved, setSaved] = useState(false);
  const problem = pw ? passwordProblem(pw, again, username) : '';

  const submit = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError('');
    setSaved(false);
    try {
      await api.changePassword(oldPw, pw);
      setOldPw(''); setPw(''); setAgain('');
      setSaved(true);
      await onDone?.();
    } catch (err) {
      setError(err?.detail || describeStaffError(err).text);
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="panel" onSubmit={submit} data-testid="password-form">
      <label className="field"><span>Aktuelles Passwort</span>
        <input type="password" value={oldPw} onChange={(e) => setOldPw(e.target.value)} autoComplete="current-password" required data-testid="pw-old" />
      </label>
      <label className="field"><span>Neues Passwort (mindestens {MIN_PASSWORD} Zeichen)</span>
        <input type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="new-password" required data-testid="pw-new" />
      </label>
      <label className="field"><span>Neues Passwort wiederholen</span>
        <input type="password" value={again} onChange={(e) => setAgain(e.target.value)} autoComplete="new-password" required data-testid="pw-again" />
      </label>
      {problem && <p className="warn" data-testid="pw-problem">{problem}</p>}
      {error && <p className="warn" role="alert" data-testid="pw-error">{error}</p>}
      {saved && <p role="status" className="ok-text" data-testid="pw-saved">Passwort geändert.</p>}
      <button type="submit" className="btn primary" disabled={busy || !oldPw || !pw || Boolean(passwordProblem(pw, again, username))} data-testid="pw-submit">
        {busy ? 'Wird gespeichert …' : 'Passwort ändern'}
      </button>
    </form>
  );
}

/** "Mein Konto": who am I, which roles, change the password. */
export function Account({ api }) {
  const auth = useAuth();
  const u = auth.user;
  return (
    <main className="page staffpage" data-testid="account-page">
      <PageTitle>Mein Konto</PageTitle>
      <div className="panel">
        <p><strong>{u.displayName}</strong> ({u.username})</p>
        <p>Rollen: <span data-testid="account-roles">{rolesText(u.roles)}</span></p>
        {u.mode === 'off' && <p className="warn">Die Anmeldung ist am Server abgeschaltet (Entwicklungsmodus).</p>}
      </div>
      {u.mode === 'oidc' && <p className="muted">Konto, Passwort und Rollen werden in Keycloak verwaltet.</p>}
      {u.mode === 'local' && (
        <>
          <h2>Passwort ändern</h2>
          <PasswordForm api={api} username={u.username} />
        </>
      )}
    </main>
  );
}
