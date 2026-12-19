import { describe, expect, it } from 'vitest';
import { ApiError, createApi } from './api.js';
import { actionLabel, canView, dayBoundary, homeHash, outcomeInfo, passwordProblem, ROUTE_ROLES } from './auth.js';
import { describeStaffError, routeOf } from './staff.js';

const reply = (status, body, headers = {}) => async () => ({
  ok: status >= 200 && status < 300, status, headers,
  text: async () => (body === undefined ? '' : JSON.stringify(body)),
});

describe('who may see which page', () => {
  it('a role sees only its pages', () => {
    expect(canView('start', ['STAFF'])).toBe(true);
    expect(canView('start', ['AUDITOR'])).toBe(false);
    expect(canView('countersign', ['STAFF'])).toBe(false);
    expect(canView('countersign', ['DOCTOR'])).toBe(true);
    expect(canView('audit', ['AUDITOR'])).toBe(true);
    expect(canView('audit', ['STAFF', 'DOCTOR'])).toBe(false);
    for (const n of ['admin', 'adminVersion', 'adminDelivery', 'adminValidity', 'adminUsers']) {
      expect(canView(n, ['ADMIN'])).toBe(true);
      expect(canView(n, ['STAFF', 'DOCTOR', 'AUDITOR'])).toBe(false);
    }
  });

  it('account is for everybody, unknown pages (also the removed settings page) for nobody', () => {
    expect(canView('settings', ['ADMIN'])).toBe(false);
    expect(canView('account', [])).toBe(true);
    expect(canView('nonsense', ['ADMIN'])).toBe(false);
  });

  it('the auditor cannot reach any page that changes something', () => {
    for (const n of ['start', 'countersign', 'sessions', 'admin', 'adminUsers']) expect(canView(n, ['AUDITOR'])).toBe(false);
  });

  it('every route the router knows has a rule', () => {
    const hashes = ['#/', '#/consents', '#/consents/1', '#/consents/1/countersign', '#/sessions', '#/verify', '#/admin',
      '#/admin/versions/1', '#/admin/validity', '#/admin/delivery', '#/admin/users', '#/audit', '#/account'];
    for (const h of hashes) expect(Object.keys(ROUTE_ROLES)).toContain(routeOf(h).name);
  });

  it('landing page is the first allowed one', () => {
    expect(homeHash(['STAFF'])).toBe('#/');
    expect(homeHash(['DOCTOR'])).toBe('#/consents');
    expect(homeHash(['AUDITOR'])).toBe('#/consents');
    expect(homeHash(['ADMIN'])).toBe('#/audit');
    expect(homeHash([])).toBe('#/account');
  });
});

describe('password rules (same as the server)', () => {
  it('checks length, user name, variety and repetition', () => {
    expect(passwordProblem('short')).toMatch(/12/);
    expect(passwordProblem('aaaaaaaaaaaaaa')).toMatch(/einfach/);
    expect(passwordProblem('my-alice-password', undefined, 'alice')).toMatch(/Benutzernamen/);
    expect(passwordProblem('correct horse battery', 'other')).toMatch(/nicht gleich/);
    expect(passwordProblem('correct horse battery', 'correct horse battery', 'alice')).toBe('');
    expect(passwordProblem('x'.repeat(129))).toMatch(/128/);
  });
});

describe('audit helpers', () => {
  it('labels known actions and shows unknown ones as they are', () => {
    expect(actionLabel('consent.pdf.download')).toBe('PDF heruntergeladen');
    expect(actionLabel('something.new')).toBe('something.new');
    expect(outcomeInfo('DENIED').tone).toBe('bad');
    expect(outcomeInfo('SUCCESS').tone).toBe('ok');
  });
  it('day boundaries are ISO times; empty stays empty', () => {
    expect(dayBoundary('')).toBe('');
    expect(dayBoundary('garbage')).toBe('');
    const a = new Date(dayBoundary('2026-12-19')); const b = new Date(dayBoundary('2026-12-19', true));
    expect(b - a).toBe(86_399_999);
  });
});

describe('api with login', () => {
  const calls = [];
  const make = (handler) => createApi('http://x', async (url, init) => { calls.push({ url, init }); return handler(url, init)(); });

  it('sends cookies with every request', async () => {
    calls.length = 0;
    const api = make(() => reply(200, []));
    await api.listFormVersions();
    expect(calls[0].init.credentials).toBe('include');
  });

  it('takes the CSRF token from login and sends it on state-changing calls only', async () => {
    calls.length = 0;
    const api = make((url) => (url.endsWith('/auth/login') ? reply(200, { username: 'a', csrfToken: 'T1', roles: ['STAFF'] }) : reply(200, {})));
    await api.getDelivery();
    expect(calls[0].init.headers['X-CSRF-Token']).toBeUndefined();
    await api.login('a', 'pw');
    await api.getDelivery();
    await api.cancelSession('s1');
    await api.startSession({});
    expect(calls[2].init.headers['X-CSRF-Token']).toBeUndefined();   // GET
    expect(calls[3].init.headers['X-CSRF-Token']).toBe('T1');
    expect(calls[4].init.headers['X-CSRF-Token']).toBe('T1');
  });

  it('logout forgets the token', async () => {
    calls.length = 0;
    const api = make((url) => (url.endsWith('/auth/me') ? reply(200, { csrfToken: 'T2' }) : reply(204)));
    await api.me();
    await api.logout();
    await api.cancelSession('s1');
    expect(calls[1].init.headers['X-CSRF-Token']).toBe('T2');
    expect(calls[2].init.headers['X-CSRF-Token']).toBeUndefined();
  });

  it('401 and 403 become their own kinds, code CSRF and PASSWORD_CHANGE_REQUIRED too', async () => {
    const e1 = await make(() => reply(401, { detail: 'Please sign in.' })).listSessions().catch((e) => e);
    expect(e1).toBeInstanceOf(ApiError);
    expect(e1.kind).toBe('unauthenticated');
    expect((await make(() => reply(403, { code: 'FORBIDDEN' })).listSessions().catch((e) => e)).kind).toBe('forbidden');
    expect((await make(() => reply(403, { code: 'CSRF' })).listSessions().catch((e) => e)).kind).toBe('csrf');
    expect((await make(() => reply(403, { code: 'PASSWORD_CHANGE_REQUIRED' })).listSessions().catch((e) => e)).kind).toBe('password_change');
    expect((await make(() => reply(429, { detail: 'locked' })).login('a', 'b').catch((e) => e)).kind).toBe('locked');
  });

  it('a 401 on any call but the login tells the app the login ran out; a wrong password does not', async () => {
    let n = 0;
    const api = make(() => reply(401, { detail: 'x' }));
    api.setOnUnauthorized(() => { n += 1; });
    await api.listSessions().catch(() => {});
    expect(n).toBe(1);
    await api.login('a', 'wrong').catch(() => {});
    expect(n).toBe(1);
  });

  it('audit filters skip empty values', async () => {
    calls.length = 0;
    const api = make(() => reply(200, { total: 0, entries: [] }));
    await api.listAudit({ actor: ' alice ', action: 'consent.*', outcome: '', from: undefined, limit: 50 });
    expect(calls[0].url).toBe('http://x/admin/audit?actor=alice&action=consent.*&limit=50');
  });

  it('error texts for the new kinds', () => {
    expect(describeStaffError({ kind: 'forbidden' }).text).toMatch(/Berechtigung/);
    expect(describeStaffError({ kind: 'locked', detail: 'Gesperrt bis 10 Uhr' }).text).toBe('Gesperrt bis 10 Uhr');
  });
});
