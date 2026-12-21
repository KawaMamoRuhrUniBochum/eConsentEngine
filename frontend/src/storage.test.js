import { describe, expect, it } from 'vitest';
import { createSessionMemory } from './storage.js';

function fakeStore() {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k), m };
}

describe('session memory', () => {
  it('keeps the draft per session', () => {
    const store = fakeStore();
    const a = createSessionMemory('s1', store);
    a.saveDraft({ Q1: 'YES' });
    expect(createSessionMemory('s1', store).loadDraft()).toEqual({ Q1: 'YES' });
    expect(createSessionMemory('s2', store).loadDraft()).toEqual({});
    a.clearDraft();
    expect(a.loadDraft()).toEqual({});
  });

  it('the attempt (key and signing time) is created once and reused on every retry', () => {
    const store = fakeStore();
    let keys = 0;
    let clock = 0;
    const times = ['2026-12-16T10:00:00.000Z', '2026-12-16T10:05:00.000Z'];
    const mk = () => createSessionMemory('s1', store, () => new Date(times[clock++]), () => 'key-' + ++keys);
    const first = mk().attempt();
    const again = mk().attempt(); // e.g. after a page reload
    expect(first).toEqual({ idempotencyKey: 'key-1', signedAt: '2026-12-16T10:00:00.000Z' });
    expect(again).toEqual(first);
  });

  it('resetAttempt gives the next attempt a new key and time', () => {
    const store = fakeStore();
    let n = 0;
    const mem = createSessionMemory('s1', store, () => new Date(2026, 11, 16, 10, n), () => 'key-' + ++n);
    const a = mem.attempt();
    mem.resetAttempt();
    expect(mem.attempt().idempotencyKey).not.toBe(a.idempotencyKey);
  });

  it('stores the result and the name', () => {
    const mem = createSessionMemory('s1', fakeStore());
    expect(mem.loadResult()).toBeNull();
    mem.saveResult({ consentId: 'c1', status: 'READY' });
    mem.setName('Max');
    expect(mem.loadResult()).toEqual({ consentId: 'c1', status: 'READY' });
    expect(mem.getName()).toBe('Max');
  });

  it('remembers that the person confirmed their details, per session', () => {
    const store = fakeStore();
    const a = createSessionMemory('s1', store);
    expect(a.identityConfirmed()).toBe(false);
    a.setIdentityConfirmed();
    expect(createSessionMemory('s1', store).identityConfirmed()).toBe(true);
    expect(createSessionMemory('s2', store).identityConfirmed()).toBe(false);
    expect(createSessionMemory('s1', null).identityConfirmed()).toBe(false);
  });

  it('works without storage and survives a storage that throws', () => {
    const none = createSessionMemory('s1', null);
    none.saveDraft({ Q1: 'YES' });
    expect(none.loadDraft()).toEqual({});
    expect(none.attempt().idempotencyKey).toBeTruthy();

    const broken = { getItem() { throw new Error('denied'); }, setItem() { throw new Error('full'); }, removeItem() { throw new Error('x'); } };
    const mem = createSessionMemory('s1', broken);
    expect(() => { mem.saveDraft({}); mem.resetAttempt(); mem.saveResult({}); }).not.toThrow();
    expect(mem.loadDraft()).toEqual({});
  });

  it('a damaged value in storage is ignored', () => {
    const store = fakeStore();
    store.setItem('econsent.draft.s1', '{not json');
    expect(createSessionMemory('s1', store).loadDraft()).toEqual({});
  });

  it('keeps the name of a second legal representative apart from the first', () => {
    const store = new Map();
    const fake = { getItem: (k) => (store.has(k) ? store.get(k) : null), setItem: (k, v) => store.set(k, v), removeItem: (k) => store.delete(k) };
    const m = createSessionMemory('g1', fake);
    m.setName('Erika Muster'); m.setName2('Hans Muster');
    expect(createSessionMemory('g1', fake).getName()).toBe('Erika Muster');
    expect(createSessionMemory('g1', fake).getName2()).toBe('Hans Muster');
    expect(createSessionMemory('g2', fake).getName2()).toBe('');
  });
});
