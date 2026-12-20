/** Rules for the Widerruf (revocation) on the tablet, free of React so they can be tested. */
import { NO, YES, plainText } from './answers.js';

/**
 * The readable name of a question. Must give the same text as the server (ConsentPdfService.readableName),
 * because the patient sees it here and the PDF prints it: title, else short text, else label, else module name.
 */
export function readableName(block) {
  for (const html of [block.titleHtml, block.shortText, block.label]) {
    const text = plainText(html);
    if (text) return text.length > 160 ? `${text.slice(0, 157)}...` : text;
  }
  return block.moduleName ?? '';
}

/** 2026-12-19T22:30:00Z -> 19.12.2026 (German time, like the PDF). */
export function germanDay(iso) {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  return new Intl.DateTimeFormat('de-DE', { timeZone: 'Europe/Berlin', day: '2-digit', month: '2-digit', year: 'numeric' }).format(d);
}

/**
 * The sentences the patient signs. Same wording as RevocationText.java; the PDF prints the server's version.
 * Returns { lead, names, closing: [..] }.
 */
export function statement({ originalSignedAt, originalConsentId, names, all }) {
  const when = originalSignedAt ? germanDay(originalSignedAt) : '';
  const lead = `${all ? 'Ich widerrufe hiermit meine gesamte Einwilligung' : 'Ich widerrufe hiermit meine Einwilligung für die folgenden Bereiche'}`
    + `${when ? ` vom ${when}` : ''} (Einwilligung Nr. ${originalConsentId})${all ? ', für die Zukunft.' : ', für die Zukunft:'}`;
  const closing = ['Die Rechtmäßigkeit der bis zum Widerruf erfolgten Verarbeitung wird dadurch nicht berührt.'];
  if (!all) closing.push('Meine übrigen Einwilligungen bleiben unverändert bestehen.');
  return { lead, names: all ? [] : names, closing };
}

/** The questions the patient may withdraw: answered yes before, in form order. */
export function withdrawable(blocks, acceptedKeys) {
  const accepted = new Set(acceptedKeys ?? []);
  return blocks.filter((b) => b.type === 'QUESTION' && accepted.has(b.moduleKey));
}

/** All answers of the submission: withdrawn questions NO, other earlier yes stay YES, everything else NO. */
export function revocationAnswers(blocks, acceptedKeys, revokedKeys) {
  const accepted = new Set(acceptedKeys ?? []);
  const revoked = new Set(revokedKeys);
  const out = {};
  for (const b of blocks) {
    if (b.type !== 'QUESTION') continue;
    out[b.moduleKey] = accepted.has(b.moduleKey) && !revoked.has(b.moduleKey) ? YES : NO;
  }
  return out;
}

/** True when every question that was answered yes is withdrawn. */
export const revokesAll = (acceptedKeys, revokedKeys) => (acceptedKeys ?? []).length > 0 && acceptedKeys.every((k) => revokedKeys.includes(k));
