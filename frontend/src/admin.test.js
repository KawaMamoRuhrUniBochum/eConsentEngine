import { describe, expect, it } from 'vitest';
import { ApiError, createApi } from './api.js';
import { SIGNER_ROLES, isGuardianForm } from './admin.js';
import {
  buildValidityRequest, canActivate, describeAdminError, describeValidity, missingRows, parseRulesFile, rowProblem,
  sourceInfo, toEditRows, versionStatusInfo, deliveryStatusInfo, nextStep, targetLabel, parseTemplateFile,
} from './admin.js';
import { routeOf } from './staff.js';

const policies = [
  { code: 'A', display: 'Alpha', modules: ['M1'], durationYears: 30, inclusiveEndDay: true, source: 'CATALOG' },
  { code: 'B', display: 'Beta', modules: ['M2'], durationYears: null, inclusiveEndDay: null, source: 'MISSING' },
];

describe('admin routes', () => {
  it('knows the admin pages', () => {
    expect(routeOf('#/admin')).toEqual({ name: 'admin' });
    expect(routeOf('#/admin/')).toEqual({ name: 'admin' });
    expect(routeOf('#/admin/validity')).toEqual({ name: 'adminValidity' });
    expect(routeOf('#/admin/versions/fv%201')).toEqual({ name: 'adminVersion', id: 'fv 1' });
    expect(routeOf('#/admin/other')).toEqual({ name: 'start' });
  });
});

describe('validity rows', () => {
  it('a policy without values is missing and blocks activation', () => {
    const rows = toEditRows(policies);
    expect(rows[1].years).toBe('');
    expect(missingRows(rows).map((r) => r.code)).toEqual(['B']);
    expect(canActivate(rows)).toBe(false);
  });
  it('after entering a value activation is possible', () => {
    const rows = toEditRows(policies);
    rows[1].years = '5';
    expect(canActivate(rows)).toBe(true);
  });
  it('no policies at all cannot be activated', () => {
    expect(canActivate([])).toBe(false);
  });
  it('rejects non numbers and out-of-range values; a half-typed value counts as missing', () => {
    const r = toEditRows(policies)[1];
    expect(rowProblem({ ...r, years: '' })).toBe('');
    expect(rowProblem({ ...r, years: '5' })).toBe('');
    expect(rowProblem({ ...r, years: '0' })).not.toBe('');
    expect(rowProblem({ ...r, years: '151' })).not.toBe('');
    expect(rowProblem({ ...r, years: '2.5' })).not.toBe('');
    expect(rowProblem({ ...r, years: 'abc' })).not.toBe('');
    expect(canActivate([{ ...r, years: 'abc' }])).toBe(false);
  });
  it('builds the request: empty rows stay missing', () => {
    const rows = toEditRows(policies);
    rows[0].years = '10';
    rows[0].inclusive = false;
    expect(buildValidityRequest(rows)).toEqual({ rules: [
      { code: 'A', durationYears: 10, inclusiveEndDay: false },
      { code: 'B', durationYears: null, inclusiveEndDay: null },
    ] });
  });
  it('texts', () => {
    expect(describeValidity({ durationYears: 1, inclusiveEndDay: false })).toBe('1 Jahr');
    expect(describeValidity({ durationYears: 30, inclusiveEndDay: true })).toBe('30 Jahre, Endtag eingeschlossen');
    expect(describeValidity({ durationYears: null })).toBe('fehlt');
    expect(sourceInfo('MISSING').tone).toBe('bad');
    expect(versionStatusInfo('DRAFT').label).toBe('Entwurf');
    expect(versionStatusInfo('X').label).toBe('X');
  });
});

describe('rules file', () => {
  const ok = JSON.stringify([{ code: 'A', display: 'a', durationYears: 30, inclusiveEndDay: true }]);
  it('reads the policy-validity-rules.json format', () => {
    expect(parseRulesFile(ok)).toEqual([{ code: 'A', display: 'a', durationYears: 30, inclusiveEndDay: true }]);
  });
  it('rejects bad files with a readable message', () => {
    expect(() => parseRulesFile('nope')).toThrow(/JSON/);
    expect(() => parseRulesFile('[]')).toThrow(/Liste/);
    expect(() => parseRulesFile('{"a":1}')).toThrow(/Liste/);
    expect(() => parseRulesFile(JSON.stringify([{ code: 'A', durationYears: 0, inclusiveEndDay: true }]))).toThrow(/durationYears/);
    expect(() => parseRulesFile(JSON.stringify([{ code: 'A', durationYears: 3 }]))).toThrow(/inclusiveEndDay/);
    expect(() => parseRulesFile(JSON.stringify([{ code: 'A', durationYears: 3, inclusiveEndDay: true }, { code: 'A', durationYears: 3, inclusiveEndDay: true }]))).toThrow(/doppelt/);
  });
});

describe('errors', () => {
  it('shows the stage and message of every problem', () => {
    const info = describeAdminError(new ApiError({ kind: 'rejected', status: 422, problems: [{ stage: 'validity', message: 'No validity period for policy B' }] }));
    expect(info.items).toEqual(['validity: No validity period for policy B']);
  });
  it('conflict and bad request show the server text', () => {
    expect(describeAdminError({ kind: 'conflict', detail: 'Only a draft' }).text).toBe('Only a draft');
    expect(describeAdminError({ kind: 'bad_request', detail: 'durationYears' }).text).toBe('durationYears');
    expect(describeAdminError({ kind: 'network' }).retry).toBe(true);
  });
});

describe('admin api calls', () => {
  const calls = [];
  const fakeFetch = async (url, init) => {
    calls.push({ url, method: init.method, body: init.body });
    return { ok: true, status: init.method === 'DELETE' ? 204 : 200, text: async () => (init.method === 'DELETE' ? '' : '{"x":1}') };
  };
  const api = createApi('http://h', fakeFetch);
  it('uses the admin paths', async () => {
    await api.adminSetValidity('v 1', { rules: [] });
    await api.adminActivate('v1', { retireOthers: true, rememberInCatalog: false });
    await api.adminDeleteDraft('v1');
    await api.deleteCatalog('2.16.1');
    await api.importCatalog([{ code: 'A' }], true);
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'PUT http://h/admin/form-versions/v%201/validity',
      'POST http://h/admin/form-versions/v1/activate',
      'DELETE http://h/admin/form-versions/v1',
      'DELETE http://h/admin/policy-validity?code=2.16.1',
      'POST http://h/admin/policy-validity/import',
    ]);
    expect(JSON.parse(calls[1].body)).toEqual({ retireOthers: true, rememberInCatalog: false });
    expect(JSON.parse(calls[4].body)).toEqual({ rules: [{ code: 'A' }], replace: true });
  });
});



describe('delivery', () => {
  it('route and labels', () => {
    expect(routeOf('#/admin/delivery')).toEqual({ name: 'adminDelivery' });
    expect(targetLabel('gics')).toBe('gICS');
    expect(targetLabel('none')).toBe('Ausgeschaltet');
    expect(targetLabel('x')).toBe('x');
    expect(deliveryStatusInfo('FAILED').tone).toBe('bad');
    expect(deliveryStatusInfo('SENT').label).toBe('Zugestellt');
  });
  it('says what happens next', () => {
    expect(nextStep({ status: 'SENT', remoteRef: 'Consent/c-1' }, 8)).toBe('Consent/c-1');
    expect(nextStep({ status: 'PENDING', attempts: 0 }, 8)).toMatch(/gleich/);
    expect(nextStep({ status: 'PENDING', attempts: 2 }, 8)).toBe('Versuch 3 von 8');
    expect(nextStep({ status: 'FAILED', attempts: 1 }, 8)).toMatch(/Erneut senden/);
  });
  it('calls the delivery endpoints', async () => {
    const calls = [];
    const api = createApi('http://h', async (url, init) => { calls.push(`${init.method} ${url}`); return { ok: true, status: 200, text: async () => '{"ok":true}' }; });
    await api.getDelivery(); await api.retryDelivery('c 1'); await api.testDelivery();
    expect(calls).toEqual(['GET http://h/admin/delivery', 'POST http://h/admin/delivery/c%201/retry', 'POST http://h/admin/delivery/test']);
  });
});

describe('gICS withdrawal templates', () => {
  it('route and file check', () => {
    expect(routeOf('#/admin/withdrawal')).toEqual({ name: 'adminWithdrawal' });
    const ok = { templatesConsentTemplate: [{ type: 'REVOCATION', name: 'W', version: '1.1' }] };
    expect(parseTemplateFile(JSON.stringify(ok))).toEqual(ok);
    expect(() => parseTemplateFile('nonsense')).toThrow(/JSON/);
    expect(() => parseTemplateFile('[]')).toThrow(/Austauschformat/);
    expect(() => parseTemplateFile('{"templatesConsentTemplate":[{"type":"CONSENT"}]}')).toThrow(/REVOCATION/);
  });

  it('api calls', async () => {
    const calls = [];
    const api = createApi('http://h', async (url, init) => { calls.push(`${init.method} ${url} ${init.body ?? ''}`); return { ok: true, status: 200, text: async () => '[]' }; });
    await api.listWithdrawalTemplates();
    await api.putWithdrawalTemplate('PARTIAL', { a: 1 });
    await api.deleteWithdrawalTemplate('FULL');
    expect(calls).toEqual([
      'GET http://h/admin/gics-withdrawal-templates ',
      'PUT http://h/admin/gics-withdrawal-templates/PARTIAL {"a":1}',
      'DELETE http://h/admin/gics-withdrawal-templates/FULL ',
    ]);
  });
});

describe('who signs', () => {
  it('offers patient and guardian; only GUARDIAN counts as a guardian form', () => {
    expect(SIGNER_ROLES.map((r) => r.value)).toEqual(['PATIENT', 'GUARDIAN']);
    expect(isGuardianForm({ signerRole: 'GUARDIAN' })).toBe(true);
    expect(isGuardianForm({ signerRole: 'PATIENT' })).toBe(false);
    expect(isGuardianForm({})).toBe(false);
    expect(isGuardianForm(null)).toBe(false);
  });
});

import { groupPlaceholders, isPlaceholderRejection, MIN_PLACEHOLDER_REASON, placeholderLines, placeholderReasonOk } from './admin.js';

describe('leftover placeholders', () => {
  it('needs a reason of at least 10 characters (not counting blanks around it)', () => {
    expect(MIN_PLACEHOLDER_REASON).toBe(10);
    expect(placeholderReasonOk('')).toBe(false);
    expect(placeholderReasonOk(undefined)).toBe(false);
    expect(placeholderReasonOk('   kurz   ')).toBe(false);
    expect(placeholderReasonOk('Datenschutz prüft den Text')).toBe(true);
    expect(placeholderReasonOk('0123456789')).toBe(true);
  });

  it('recognises the refusal and its lines', () => {
    const err = new ApiError({ kind: 'rejected', status: 422, problems: [
      { stage: 'placeholders', message: '2 leftover placeholder(s) in the template. Fix ...' },
      { stage: 'placeholders', message: 'Modul A: [Name]' }, { stage: 'placeholders', message: 'Modul B: [Adresse]' }] });
    expect(isPlaceholderRejection(err)).toBe(true);
    expect(placeholderLines(err)).toEqual(['Modul A: [Name]', 'Modul B: [Adresse]']);
    expect(isPlaceholderRejection(new ApiError({ kind: 'rejected', problems: [{ stage: 'validity', message: 'x' }] }))).toBe(false);
    expect(isPlaceholderRejection(new ApiError({ kind: 'conflict' }))).toBe(false);
    expect(isPlaceholderRejection(null)).toBe(false);
  });

  it('groups findings by place, keeping the order', () => {
    const g = groupPlaceholders([{ where: 'Modul A', text: '1' }, { where: 'Modul B', text: '2' }, { where: 'Modul A', text: '3' }]);
    expect(g.map((x) => [x.where, x.items.map((i) => i.text)])).toEqual([['Modul A', ['1', '3']], ['Modul B', ['2']]]);
    expect(groupPlaceholders(undefined)).toEqual([]);
  });

  it('sends the reason with the activation and as a query parameter with a withdrawal template', async () => {
    const calls = [];
    const api = createApi('http://h', async (url, init) => { calls.push(`${init.method} ${url} ${init.body ?? ''}`); return { ok: true, status: 200, text: async () => '{}' }; });
    await api.adminActivate('v1', { retireOthers: false, rememberInCatalog: true, placeholderReason: 'Text wird geprüft' });
    await api.adminActivate('v1', {});
    await api.putWithdrawalTemplate('PARTIAL', { a: 1 }, 'Stelle folgt vor dem Start');
    expect(calls).toEqual([
      'POST http://h/admin/form-versions/v1/activate {"retireOthers":false,"rememberInCatalog":true,"placeholderReason":"Text wird geprüft"}',
      'POST http://h/admin/form-versions/v1/activate {"retireOthers":false,"rememberInCatalog":true}',
      'PUT http://h/admin/gics-withdrawal-templates/PARTIAL?placeholderReason=Stelle%20folgt%20vor%20dem%20Start {"a":1}',
    ]);
  });
});
