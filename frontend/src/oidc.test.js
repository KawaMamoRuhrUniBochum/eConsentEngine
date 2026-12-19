import { describe, expect, it } from 'vitest';
import { createApi } from './api.js';
import { buildAuthUrl, createOidc, pkceChallenge } from './oidc.js';

const CFG = { authority: 'http://kc/realms/econsent', clientId: 'econsent-app', scope: 'openid profile' };
const DISCOVERY = { authorization_endpoint: 'http://kc/auth', token_endpoint: 'http://kc/token', end_session_endpoint: 'http://kc/logout' };

function setup({ search = '', hash = '#/consents', tokenReply } = {}) {
  const store = new Map();
  const storage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, v), removeItem: (k) => store.delete(k) };
  const location = { origin: 'http://localhost:5173', search, hash, assigned: null, assign(u) { this.assigned = u; } };
  const history = { replaced: null, replaceState(_a, _b, u) { this.replaced = u; } };
  const calls = [];
  let clock = 1_000_000;
  const fetchImpl = async (url, init = {}) => {
    calls.push({ url, init });
    const ok = (body) => ({ ok: true, status: 200, text: async () => JSON.stringify(body) });
    if (url.endsWith('/.well-known/openid-configuration')) return ok(DISCOVERY);
    if (url === 'http://kc/token') {
      const r = typeof tokenReply === 'function' ? tokenReply(new URLSearchParams(init.body)) : tokenReply;
      if (r?.fail) return { ok: false, status: 400, text: async () => JSON.stringify({ error: 'invalid_grant', error_description: 'Token is not active' }) };
      return ok(r ?? { access_token: 'A1', refresh_token: 'R1', id_token: 'I1', expires_in: 300 });
    }
    return { ok: false, status: 404, text: async () => '' };
  };
  const oidc = createOidc(CFG, { fetchImpl, storage, location, history, now: () => clock });
  return { oidc, store, location, history, calls, advance: (ms) => { clock += ms; } };
}

describe('PKCE', () => {
  it('matches the example of RFC 7636', async () => {
    expect(await pkceChallenge('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk')).toBe('E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM');
  });
  it('authorization address carries code flow, S256 and the state', () => {
    const u = new URL(buildAuthUrl({ endpoint: 'http://kc/auth', clientId: 'c', redirectUri: 'http://x/', scope: 'openid', state: 'S', challenge: 'CH' }));
    expect(Object.fromEntries(u.searchParams)).toEqual({ response_type: 'code', client_id: 'c', redirect_uri: 'http://x/', scope: 'openid', state: 'S', code_challenge: 'CH', code_challenge_method: 'S256' });
  });
});

describe('login at Keycloak', () => {
  it('goes to the authorization endpoint with a challenge that belongs to the stored verifier', async () => {
    const t = setup();
    await t.oidc.login('#/consents');
    const u = new URL(t.location.assigned);
    expect(u.origin + u.pathname).toBe('http://kc/auth');
    expect(u.searchParams.get('redirect_uri')).toBe('http://localhost:5173/');
    const pending = JSON.parse(t.store.get('econsent.oidc.pending'));
    expect(pending.returnHash).toBe('#/consents');
    expect(u.searchParams.get('state')).toBe(pending.state);
    expect(u.searchParams.get('code_challenge')).toBe(await pkceChallenge(pending.verifier));
    expect(pending.verifier.length).toBeGreaterThanOrEqual(43);
  });

  it('exchanges the code, checks the state and returns to the page the person came from', async () => {
    const t = setup();
    await t.oidc.login('#/admin');
    const pending = JSON.parse(t.store.get('econsent.oidc.pending'));
    const back = setup({ search: `?code=CODE1&state=${pending.state}` });
    back.store.set('econsent.oidc.pending', t.store.get('econsent.oidc.pending'));
    expect(back.oidc.hasSession()).toBe(false);
    expect(await back.oidc.handleCallback()).toBe(true);
    const body = new URLSearchParams(back.calls.find((c) => c.url === 'http://kc/token').init.body);
    expect(Object.fromEntries(body)).toEqual({ grant_type: 'authorization_code', code: 'CODE1', redirect_uri: 'http://localhost:5173/', client_id: 'econsent-app', code_verifier: pending.verifier });
    expect(back.history.replaced).toBe('http://localhost:5173/#/admin');
    expect(back.oidc.hasSession()).toBe(true);
    expect(await back.oidc.getAccessToken()).toBe('A1');
    expect(back.store.has('econsent.oidc.pending')).toBe(false);
  });

  it('refuses a callback with the wrong state or without a started login', async () => {
    const t = setup({ search: '?code=C&state=EVIL' });
    t.store.set('econsent.oidc.pending', JSON.stringify({ verifier: 'v', state: 'GOOD', returnHash: '#/' }));
    await expect(t.oidc.handleCallback()).rejects.toThrow(/state/);
    expect(t.calls.some((c) => c.url === 'http://kc/token')).toBe(false);
    const u = setup({ search: '?code=C&state=X' });
    await expect(u.oidc.handleCallback()).rejects.toThrow(/state/);
    expect(u.oidc.hasSession()).toBe(false);
  });

  it('shows the error Keycloak sends back', async () => {
    const t = setup({ search: '?error=access_denied&error_description=Nicht%20erlaubt' });
    await expect(t.oidc.handleCallback()).rejects.toThrow('Nicht erlaubt');
  });

  it('does nothing when the address has no code', async () => {
    const t = setup({ search: '' });
    expect(await t.oidc.handleCallback()).toBe(false);
  });

  it('a refused code exchange is an error and no login', async () => {
    const t = setup({ search: '?code=C&state=S', tokenReply: { fail: true } });
    t.store.set('econsent.oidc.pending', JSON.stringify({ verifier: 'v', state: 'S', returnHash: '#/' }));
    await expect(t.oidc.handleCallback()).rejects.toThrow('Token is not active');
    expect(t.oidc.hasSession()).toBe(false);
  });
});

describe('tokens', () => {
  async function signedIn(extra = {}) {
    const t = setup(extra);
    t.store.set('econsent.oidc.pending', JSON.stringify({ verifier: 'v', state: 'S', returnHash: '#/' }));
    t.location.search = '?code=C&state=S';
    await t.oidc.handleCallback();
    t.calls.length = 0;
    return t;
  }

  it('returns the token while it is fresh and renews it shortly before it ends', async () => {
    const t = await signedIn({ tokenReply: (p) => (p.get('grant_type') === 'refresh_token' ? { access_token: 'A2', expires_in: 300 } : { access_token: 'A1', refresh_token: 'R1', id_token: 'I1', expires_in: 300 }) });
    expect(await t.oidc.getAccessToken()).toBe('A1');
    expect(t.calls.length).toBe(0);
    t.advance(280_000);
    expect(await t.oidc.getAccessToken()).toBe('A2');
    const body = new URLSearchParams(t.calls.find((c) => c.url === 'http://kc/token').init.body);
    expect(body.get('grant_type')).toBe('refresh_token');
    expect(body.get('refresh_token')).toBe('R1');
    t.advance(280_000);
    expect(await t.oidc.getAccessToken()).toBe('A2'.length ? 'A2' : '');   // refresh token R1 is kept when the answer has no new one
  });

  it('parallel requests share one refresh', async () => {
    const t = await signedIn();
    t.advance(290_000);
    const all = await Promise.all([t.oidc.getAccessToken(), t.oidc.getAccessToken(), t.oidc.getAccessToken()]);
    expect(all).toEqual(['A1', 'A1', 'A1']);
    expect(t.calls.filter((c) => c.url === 'http://kc/token').length).toBe(1);
  });

  it('a refused refresh ends the login', async () => {
    const t = await signedIn({ tokenReply: (p) => (p.get('grant_type') === 'refresh_token' ? { fail: true } : { access_token: 'A1', refresh_token: 'R1', expires_in: 300 }) });
    t.advance(299_000);
    expect(await t.oidc.getAccessToken()).toBeNull();
    expect(t.oidc.hasSession()).toBe(false);
  });

  it('without a refresh token the login ends with the access token', async () => {
    const t = await signedIn({ tokenReply: { access_token: 'A1', expires_in: 60 } });
    t.advance(40_000);
    expect(await t.oidc.getAccessToken()).toBeNull();
  });

  it('logout forgets the tokens and goes to the end-session endpoint with the id token', async () => {
    const t = await signedIn();
    await t.oidc.logout();
    expect(t.oidc.hasSession()).toBe(false);
    const u = new URL(t.location.assigned);
    expect(u.origin + u.pathname).toBe('http://kc/logout');
    expect(u.searchParams.get('id_token_hint')).toBe('I1');
    expect(u.searchParams.get('post_logout_redirect_uri')).toBe('http://localhost:5173/');
  });
});

describe('api with a token provider', () => {
  it('sends the Bearer token, but not to the public config call', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return { ok: true, status: 200, text: async () => '{}' }; });
    api.setTokenProvider(async () => 'TOK');
    await api.getAuthConfig();
    await api.me();
    expect(calls[0].init.headers.Authorization).toBeUndefined();
    expect(calls[1].init.headers.Authorization).toBe('Bearer TOK');
  });
  it('no token, no header', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push(init); return { ok: true, status: 200, text: async () => '{}' }; });
    api.setTokenProvider(async () => null);
    await api.me();
    expect(calls[0].headers.Authorization).toBeUndefined();
  });
});
