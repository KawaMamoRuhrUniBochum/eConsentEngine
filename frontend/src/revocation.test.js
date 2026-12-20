import { describe, expect, it } from 'vitest';
import { germanDay, readableName, revocationAnswers, revokesAll, statement, withdrawable } from './revocation.js';

const blocks = [
  { type: 'INFO', moduleKey: 'i' },
  { type: 'QUESTION', moduleKey: 'a', titleHtml: '<b>A und B</b>' },
  { type: 'QUESTION', moduleKey: 'b', titleHtml: '', shortText: '', label: 'Label B', moduleName: 'mod-b' },
  { type: 'QUESTION', moduleKey: 'c', moduleName: 'mod-c' },
];

describe('revocation rules', () => {
  it('readableName falls back from title to label to module name and cuts at 160', () => {
    expect(readableName(blocks[1])).toBe('A und B');
    expect(readableName(blocks[2])).toBe('Label B');
    expect(readableName(blocks[3])).toBe('mod-c');
    const long = readableName({ titleHtml: 'x'.repeat(200) });
    expect(long).toBe('x'.repeat(157) + '...');
    expect(long.length).toBe(160);
  });

  it('germanDay uses German time', () => {
    expect(germanDay('2026-12-19T22:30:00Z')).toBe('19.12.2026');
    expect(germanDay('2026-12-19T23:30:00Z')).toBe('20.12.2026');
    expect(germanDay('nonsense')).toBe('');
  });

  it('statement has the same wording as RevocationText.java', () => {
    const part = statement({ originalSignedAt: '2026-12-19T22:30:00Z', originalConsentId: 'abc', names: ['A & B', 'C'], all: false });
    expect(part.lead).toBe('Ich widerrufe hiermit meine Einwilligung für die folgenden Bereiche vom 19.12.2026 (Einwilligung Nr. abc), für die Zukunft:');
    expect(part.names).toEqual(['A & B', 'C']);
    expect(part.closing).toEqual([
      'Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.',
      'Meine übrigen Einwilligungen bleiben unverändert bestehen.']);
    const all = statement({ originalSignedAt: '2026-12-19T22:30:00Z', originalConsentId: 'abc', names: ['A'], all: true });
    expect(all.lead).toBe('Ich widerrufe hiermit meine gesamte Einwilligung vom 19.12.2026 (Einwilligung Nr. abc), für die Zukunft.');
    expect(all.names).toEqual([]);
    expect(all.closing).toEqual(['Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.']);
  });

  it('only earlier yes answers can be withdrawn', () => {
    expect(withdrawable(blocks, ['a', 'c']).map((b) => b.moduleKey)).toEqual(['a', 'c']);
    expect(withdrawable(blocks, undefined)).toEqual([]);
  });

  it('revocationAnswers keeps the other yes answers and never grants new ones', () => {
    expect(revocationAnswers(blocks, ['a', 'b'], ['a'])).toEqual({ a: 'NO', b: 'YES', c: 'NO' });
    expect(revocationAnswers(blocks, ['a', 'b'], ['a', 'b'])).toEqual({ a: 'NO', b: 'NO', c: 'NO' });
  });

  it('revokesAll is true only when everything agreed to is withdrawn', () => {
    expect(revokesAll(['a', 'b'], ['a', 'b'])).toBe(true);
    expect(revokesAll(['a', 'b'], ['a'])).toBe(false);
    expect(revokesAll([], [])).toBe(false);
  });
});
