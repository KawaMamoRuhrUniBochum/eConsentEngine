import { describe, expect, it } from 'vitest';
import {
  blockers, buildSubmission, canContinue, describeProblem, excerpt, firstOpenQuestion,
  plainText, progress, questionsOf, sanitizeDraft,
} from './answers.js';

const blocks = [
  { type: 'INFO', moduleKey: 'I1', mandatory: false },
  { type: 'QUESTION', moduleKey: 'Q1', mandatory: true },
  { type: 'QUESTION', moduleKey: 'Q2', mandatory: false },
  { type: 'INFO', moduleKey: 'I2', mandatory: false },
  { type: 'QUESTION', moduleKey: 'Q3', mandatory: false },
];

describe('questions and progress', () => {
  it('only QUESTION blocks count', () => {
    expect(questionsOf(blocks).map((b) => b.moduleKey)).toEqual(['Q1', 'Q2', 'Q3']);
    expect(progress(blocks, {})).toEqual({ answered: 0, total: 3 });
    expect(progress(blocks, { Q1: 'YES', Q3: 'NO', I1: 'YES' })).toEqual({ answered: 2, total: 3 });
  });

  it('a value that is neither YES nor NO is not an answer', () => {
    expect(progress(blocks, { Q1: 'MAYBE', Q2: '' }).answered).toBe(0);
  });
});

describe('blockers', () => {
  it('lists unanswered questions in display order', () => {
    expect(blockers(blocks, { Q2: 'YES' })).toEqual([
      { moduleKey: 'Q1', reason: 'unanswered' },
      { moduleKey: 'Q3', reason: 'unanswered' },
    ]);
  });

  it('a declined mandatory question blocks, a declined optional one does not', () => {
    expect(blockers(blocks, { Q1: 'NO', Q2: 'NO', Q3: 'NO' })).toEqual([{ moduleKey: 'Q1', reason: 'mandatory_declined' }]);
    expect(blockers(blocks, { Q1: 'YES', Q2: 'NO', Q3: 'NO' })).toEqual([]);
  });

  it('canContinue needs a form, every answer and the mandatory ones on YES', () => {
    expect(canContinue([], {})).toBe(false);
    expect(canContinue(blocks, { Q1: 'YES', Q2: 'NO' })).toBe(false);
    expect(canContinue(blocks, { Q1: 'YES', Q2: 'NO', Q3: 'YES' })).toBe(true);
  });

  it('firstOpenQuestion skips declined-mandatory and finds the first unanswered one', () => {
    expect(firstOpenQuestion(blocks, { Q1: 'NO', Q3: 'YES' })).toBe('Q2');
    expect(firstOpenQuestion(blocks, { Q1: 'YES', Q2: 'YES', Q3: 'YES' })).toBeNull();
  });
});

describe('sanitizeDraft', () => {
  it('drops answers of other forms and invalid values', () => {
    expect(sanitizeDraft(blocks, { Q1: 'YES', OLD: 'YES', Q2: 'MAYBE', I1: 'YES', Q3: 'NO' })).toEqual({ Q1: 'YES', Q3: 'NO' });
    expect(sanitizeDraft(blocks, null)).toEqual({});
  });
});

describe('buildSubmission', () => {
  it('sends exactly the question answers, a trimmed name and the PNG as given', () => {
    const body = buildSubmission({
      blocks, answers: { Q1: 'YES', Q2: 'NO', Q3: 'YES', I1: 'YES', STALE: 'YES' },
      signerName: '  Max Mustermann ', signatureBase64: 'AQID', signedAt: '2026-12-16T10:00:00.000Z', idempotencyKey: 'k1',
    });
    expect(body).toEqual({
      idempotencyKey: 'k1',
      answers: { Q1: 'YES', Q2: 'NO', Q3: 'YES' },
      signature: { signerName: 'Max Mustermann', format: 'image/png', imageBase64: 'AQID' },
      signedAt: '2026-12-16T10:00:00.000Z',
    });
  });

  it('sends the second legal representative as secondSignature, only when given', () => {
    const base = { blocks, answers: { Q1: 'YES', Q2: 'NO', Q3: 'YES' }, signerName: 'Erika Muster', signatureBase64: 'AQID', signedAt: 't', idempotencyKey: 'k' };
    expect('secondSignature' in buildSubmission(base)).toBe(false);
    const two = buildSubmission({ ...base, second: { signerName: ' Hans Muster ', signatureBase64: 'BAUG' } });
    expect(two.secondSignature).toEqual({ signerName: 'Hans Muster', format: 'image/png', imageBase64: 'BAUG' });
    expect(two.signature.signerName).toBe('Erika Muster');
  });

  it('knows the problems of the second signature', () => {
    for (const code of ['SECOND_SIGNATURE_MISSING', 'SECOND_SIGNATURE_NOT_EXPECTED', 'SIGNERS_NOT_DIFFERENT']) {
      expect(describeProblem({ code })).not.toMatch(/unbekannt|undefined/i);
      expect(describeProblem({ code }).length).toBeGreaterThan(10);
    }
  });
});

describe('text helpers', () => {
  it('plainText removes tags and collapses whitespace', () => {
    expect(plainText('<div>Ich&nbsp;willige <strong>ein</strong></div>\n<div>ja</div>')).toBe('Ich willige ein ja');
    expect(plainText(null)).toBe('');
  });

  it('excerpt shortens long text with an ellipsis', () => {
    expect(excerpt('<p>kurz</p>')).toBe('kurz');
    const long = excerpt('<p>' + 'wort '.repeat(100) + '</p>', 50);
    expect(long.length).toBeLessThanOrEqual(50);
    expect(long.endsWith('…')).toBe(true);
  });

  it('describeProblem knows the backend codes and falls back to the server message', () => {
    expect(describeProblem({ code: 'SIGNED_AT_IN_FUTURE' })).toContain('Uhrzeit');
    expect(describeProblem({ code: 'SOMETHING_NEW', message: 'Neu' })).toBe('Neu');
    expect(describeProblem({})).toBe('Unbekanntes Problem.');
  });
});
