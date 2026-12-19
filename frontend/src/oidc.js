// Login at Keycloak (or another OpenID Connect provider): authorization code flow with PKCE, for a public client.
// The access token goes to the backend as "Authorization: Bearer ...", which checks it itself. Tokens are kept in
// sessionStorage (gone when the tab closes); they are short-lived (the backend setting of Keycloak: 5 minutes) and are renewed
// with the refresh token shortly before they expire.

const KEY = 'econsent.oidc';
const PENDING = 'econsent.oidc.pending';

export function base64url(bytes) {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function randomString(bytes = 32, cryptoImpl = globalThis.crypto) {
  return base64url(cryptoImpl.getRandomValues(new Uint8Array(bytes)));
}

/** S256 code challenge of a verifier (RFC 7636). */
export async function pkceChallenge(verifier, cryptoImpl = globalThis.crypto) {
  const digest = await cryptoImpl.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
  return base64url(new Uint8Array(digest));
}

export function buildAuthUrl({ endpoint, clientId, redirectUri, scope, state, challenge }) {
  const u = new URL(endpoint);
  u.searchParams.set('response_type', 'code');
  u.searchParams.set('client_id', clientId);
  u.searchParams.set('redirect_uri', redirectUri);
  u.searchParams.set('scope', scope);
  u.searchParams.set('state', state);
  u.searchParams.set('code_challenge', challenge);
  u.searchParams.set('code_challenge_method', 'S256');
  return u.toString();
}

function form(obj) {
  return new URLSearchParams(obj).toString();
}

function safeJson(text) {
  try { return JSON.parse(text); } catch { return null; }
}

/**
 * config: {authority, clientId, scope}. Everything with side effects is passed in so it can be tested:
 * fetchImpl, storage (sessionStorage), location ({origin, search, hash, assign}), history ({replaceState}), now.
 */
export function createOidc(config, {
  fetchImpl = (...a) => fetch(...a),
  storage = globalThis.sessionStorage,
  location = globalThis.location,
  history = globalThis.history,
  cryptoImpl = globalThis.crypto,
  now = () => Date.now(),
} = {}) {
  const redirectUri = `${location.origin}/`;
  let endpoints = null;
  let refreshing = null;

  const load = () => { try { return safeJson(storage.getItem(KEY)); } catch { return null; } };
  const save = (t) => { try { storage.setItem(KEY, JSON.stringify(t)); } catch { /* private mode: the login lasts until reload */ memory = t; } };
  const clear = () => { try { storage.removeItem(KEY); } catch { /* nothing */ } memory = null; };
  let memory = null;
  const tokens = () => load() ?? memory;

  async function discover() {
    if (endpoints) return endpoints;
    const base = config.authority.replace(/\/$/, '');
    const res = await fetchImpl(`${base}/.well-known/openid-configuration`, { headers: { Accept: 'application/json' } });
    if (!res.ok) throw new Error(`Keycloak antwortet nicht (HTTP ${res.status})`);
    const d = safeJson(await res.text());
    if (!d?.authorization_endpoint || !d?.token_endpoint) throw new Error('Unerwartete Antwort von Keycloak (Discovery)');
    endpoints = { authorize: d.authorization_endpoint, token: d.token_endpoint, logout: d.end_session_endpoint ?? null };
    return endpoints;
  }

  function store(r, previous) {
    const t = {
      access: r.access_token,
      refresh: r.refresh_token ?? previous?.refresh ?? null,
      id: r.id_token ?? previous?.id ?? null,
      expiresAt: now() + (Number(r.expires_in) || 300) * 1000,
    };
    save(t);
    return t;
  }

  async function post(url, body) {
    const res = await fetchImpl(url, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded', Accept: 'application/json' }, body: form(body) });
    const data = safeJson(await res.text());
    if (!res.ok || !data?.access_token) throw new Error(data?.error_description || data?.error || `Anmeldung abgelehnt (HTTP ${res.status})`);
    return data;
  }

  return {
    redirectUri,

    hasSession: () => Boolean(tokens()?.access),

    /** Sends the browser to the Keycloak login page. returnHash is where the app continues afterwards. */
    async login(returnHash = location.hash || '#/') {
      const ep = await discover();
      const verifier = randomString(48, cryptoImpl);
      const state = randomString(16, cryptoImpl);
      try { storage.setItem(PENDING, JSON.stringify({ verifier, state, returnHash })); } catch { /* the callback then cannot be checked: refused */ }
      location.assign(buildAuthUrl({ endpoint: ep.authorize, clientId: config.clientId, redirectUri, scope: config.scope || 'openid profile', state, challenge: await pkceChallenge(verifier, cryptoImpl) }));
    },

    /** On the way back from Keycloak (?code=...&state=...): checks the state, exchanges the code, cleans the address. Returns true if it did something. */
    async handleCallback() {
      const q = new URLSearchParams(location.search);
      if (!q.has('code') && !q.has('error')) return false;
      let pending = null;
      try { pending = safeJson(storage.getItem(PENDING)); storage.removeItem(PENDING); } catch { /* nothing */ }
      const returnHash = pending?.returnHash || '#/';
      history.replaceState(null, '', `${location.origin}/${returnHash}`);
      if (q.has('error')) throw new Error(q.get('error_description') || q.get('error'));
      if (!pending || pending.state !== q.get('state')) throw new Error('Die Anmeldung konnte nicht bestätigt werden (state). Bitte erneut versuchen.');
      const ep = await discover();
      store(await post(ep.token, { grant_type: 'authorization_code', code: q.get('code'), redirect_uri: redirectUri, client_id: config.clientId, code_verifier: pending.verifier }));
      return true;
    },

    /** A valid access token (renewed with the refresh token when it runs out within 30 seconds), or null when the login is over. */
    async getAccessToken() {
      const t = tokens();
      if (!t?.access) return null;
      if (t.expiresAt - now() > 30_000) return t.access;
      if (!t.refresh) { clear(); return null; }
      refreshing ??= (async () => {
        try {
          const ep = await discover();
          return store(await post(ep.token, { grant_type: 'refresh_token', refresh_token: t.refresh, client_id: config.clientId }), t).access;
        } catch {
          clear();
          return null;
        } finally {
          refreshing = null;
        }
      })();
      return refreshing;
    },

    /** Forgets the tokens and ends the Keycloak session (the browser leaves the page). */
    async logout() {
      const t = tokens();
      clear();
      try {
        const ep = await discover();
        if (ep.logout) {
          const u = new URL(ep.logout);
          u.searchParams.set('post_logout_redirect_uri', redirectUri);
          u.searchParams.set('client_id', config.clientId);
          if (t?.id) u.searchParams.set('id_token_hint', t.id);
          location.assign(u.toString());
        }
      } catch { /* Keycloak not reachable: the local login is gone anyway */ }
    },

    forget: clear,
  };
}
