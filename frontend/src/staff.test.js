import { describe, expect, it } from 'vitest';
import {
  buildCountersign, countersignReady, describeStaffError, formatDateTime, functionChoice, hashShort, routeOf, workflowInfo,
} from './staff.js';
import { createCountersignMemory, staffFunction } from './storage.js';

const memStore = () => {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k) };
};

describe('routeOf', () => {
  it('knows every page', () => {
    expect(routeOf('')).toEqual({ name: 'start' });
    expect(routeOf(undefined)).toEqual({ name: 'start' });
    expect(routeOf('#/')).toEqual({ name: 'start' });
    expect(routeOf('#/s/abc')).toEqual({ name: 'patient', sessionId: 'abc' });
    expect(routeOf('#/consents')).toEqual({ name: 'consents' });
    expect(routeOf('#/consents/')).toEqual({ name: 'consents' });
    expect(routeOf('#/consents/c%201')).toEqual({ name: 'consent', id: 'c 1' });
    expect(routeOf('#/consents/c1/countersign')).toEqual({ name: 'countersign', id: 'c1' });
    expect(routeOf('#/sessions')).toEqual({ name: 'sessions' });
    expect(routeOf('#/verify')).toEqual({ name: 'verify' });
  });
  it('an unknown hash falls back to the start page', () => {
    expect(routeOf('#/nonsense/x')).toEqual({ name: 'start' });
    expect(routeOf('#/consents/c1/other')).toEqual({ name: 'start' });
  });
});

describe('helpers', () => {
  it('workflow labels, unknown states are shown as they are', () => {
    expect(workflowInfo('COMPLETE').tone).toBe('ok');
    expect(workflowInfo('AWAITING_COUNTERSIGNATURE').tone).toBe('wait');
    expect(workflowInfo('NEEDS_ATTENTION').tone).toBe('bad');
    expect(workflowInfo('X').label).toBe('X');
  });
  it('function choice', () => {
    expect(functionChoice('')).toBe('');
    expect(functionChoice('Arzt')).toBe('Arzt');
    expect(functionChoice('Oberarzt')).toBe('__other__');
  });
  it('ready needs name, function and signature', () => {
    expect(countersignReady({ name: ' ', fn: 'Arzt', signed: true })).toBe(false);
    expect(countersignReady({ name: 'A', fn: ' ', signed: true })).toBe(false);
    expect(countersignReady({ name: 'A', fn: 'Arzt', signed: false })).toBe(false);
    expect(countersignReady({ name: 'A', fn: 'Arzt', signed: true })).toBe(true);
  });
  it('builds the request', () => {
    expect(buildCountersign({ name: ' Dr. A ', fn: ' Arzt ', signatureBase64: 'AAA', signedAt: 't', idempotencyKey: 'k' }))
      .toEqual({ idempotencyKey: 'k', signerName: 'Dr. A', function: 'Arzt', format: 'image/png', imageBase64: 'AAA', signedAt: 't' });
  });
  it('hash is shortened for display, empty stays a dash', () => {
    expect(hashShort('')).toBe('—');
    expect(hashShort('a'.repeat(64))).toBe('aaaaaaaaaaaaaaaa … aaaaaaaa');
  });
  it('dates', () => {
    expect(formatDateTime(null)).toBe('—');
    expect(formatDateTime('nonsense')).toBe('—');
    expect(formatDateTime('2026-12-16T10:00:00Z')).toMatch(/2026/);
  });
  it('error texts', () => {
    expect(describeStaffError({ kind: 'network' }).retry).toBe(true);
    expect(describeStaffError({ kind: 'conflict', detail: 'schon gezeichnet' }).text).toBe('schon gezeichnet');
    const r = describeStaffError({ kind: 'rejected', problems: [{ code: 'SIGNED_BEFORE_PATIENT' }, { code: 'OTHER', message: 'm' }] });
    expect(r.items[0]).toMatch(/vor der Unterschrift/);
    expect(r.items[1]).toBe('m');
  });
});

describe('storage for staff', () => {
  it('countersign attempt is stable until reset', () => {
    const store = memStore();
    let n = 0;
    const mem = () => createCountersignMemory('c1', store, () => new Date('2026-12-16T10:00:00Z'), () => `key-${++n}`);
    const a = mem().attempt();
    expect(mem().attempt()).toEqual(a);
    mem().reset();
    expect(mem().attempt().idempotencyKey).not.toBe(a.idempotencyKey);
  });
  it('attempts of different consents are independent', () => {
    const store = memStore();
    let n = 0;
    const key = () => `key-${++n}`;
    const a = createCountersignMemory('c1', store, () => new Date(), key).attempt();
    const b = createCountersignMemory('c2', store, () => new Date(), key).attempt();
    expect(a.idempotencyKey).not.toBe(b.idempotencyKey);
  });
  it('the remembered function is kept per user and has a safe default', () => {
    const m = new Map();
    const store = { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, v) };
    expect(staffFunction.load('nobody-yet', store)).toBe('');
    staffFunction.save('Dora', 'Ärztin', store);
    expect(staffFunction.load('dora', store)).toBe('Ärztin');
    expect(staffFunction.load('sven', store)).toBe('');
  });
});
