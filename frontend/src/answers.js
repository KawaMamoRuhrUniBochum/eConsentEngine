/** Rules about the answers, kept free of React so they can be tested. */

export const YES = 'YES';
export const NO = 'NO';

export const questionsOf = (blocks) => blocks.filter((b) => b.type === 'QUESTION');

/** {answered, total} over the question blocks. */
export function progress(blocks, answers) {
  const qs = questionsOf(blocks);
  return { answered: qs.filter((q) => answers[q.moduleKey] === YES || answers[q.moduleKey] === NO).length, total: qs.length };
}

/**
 * What still blocks the patient from continuing, in display order:
 *   unanswered         no answer yet
 *   mandatory_declined a mandatory question was answered NO (the backend would reject it)
 */
export function blockers(blocks, answers) {
  const out = [];
  for (const q of questionsOf(blocks)) {
    const a = answers[q.moduleKey];
    if (a !== YES && a !== NO) out.push({ moduleKey: q.moduleKey, reason: 'unanswered' });
    else if (q.mandatory && a === NO) out.push({ moduleKey: q.moduleKey, reason: 'mandatory_declined' });
  }
  return out;
}

export const canContinue = (blocks, answers) => blocks.length > 0 && blockers(blocks, answers).length === 0;

export const firstOpenQuestion = (blocks, answers) =>
  blockers(blocks, answers).find((b) => b.reason === 'unanswered')?.moduleKey ?? null;

/** Keeps only answers that belong to a question of this form (a stored draft may be from an older form). */
export function sanitizeDraft(blocks, draft) {
  const valid = new Set(questionsOf(blocks).map((q) => q.moduleKey));
  const out = {};
  for (const [k, v] of Object.entries(draft ?? {})) {
    if (valid.has(k) && (v === YES || v === NO)) out[k] = v;
  }
  return out;
}

/** Plain text of an HTML fragment for short excerpts. Uses the DOM when there is one. */
export function plainText(html) {
  if (!html) return '';
  if (typeof document !== 'undefined') {
    const d = document.createElement('div');
    d.innerHTML = html;
    return (d.textContent ?? '').replace(/\s+/g, ' ').trim();
  }
  return html.replace(/<[^>]*>/g, ' ').replace(/&nbsp;/g, ' ').replace(/\s+/g, ' ').trim();
}

export function excerpt(html, max = 140) {
  const t = plainText(html);
  return t.length <= max ? t : t.slice(0, max - 1).trimEnd() + '…';
}

/** The body for POST /sessions/{id}/submission. */
export function buildSubmission({ blocks, answers, signerName, signatureBase64, signedAt, idempotencyKey, second, dynamics }) {
  const onlyQuestions = {};
  for (const q of questionsOf(blocks)) onlyQuestions[q.moduleKey] = answers[q.moduleKey];
  return {
    idempotencyKey,
    answers: onlyQuestions,
    signature: { signerName: signerName.trim(), format: 'image/png', imageBase64: signatureBase64, ...(dynamics ? { dynamics } : {}) },
    // the second legal representative, only when two sign
    ...(second ? { secondSignature: { signerName: second.signerName.trim(), format: 'image/png', imageBase64: second.signatureBase64, ...(second.dynamics ? { dynamics: second.dynamics } : {}) } } : {}),
    signedAt,
  };
}

/** Texts for the problem codes the backend can return (see SubmissionProblem.Code). */
const PROBLEM_TEXT = {
  UNKNOWN_QUESTION: 'Eine Frage gehört nicht zu diesem Formular. Bitte laden Sie die Seite neu.',
  ANSWER_FOR_INFO_BLOCK: 'Es wurde eine Antwort für einen reinen Informationstext gesendet.',
  MISSING_ANSWER: 'Es fehlt noch eine Antwort.',
  MANDATORY_DECLINED: 'Eine erforderliche Einwilligung wurde abgelehnt.',
  SIGNATURE_MISSING: 'Die Unterschrift fehlt.',
  SIGNER_NAME_MISSING: 'Der Name fehlt.',
  SECOND_SIGNATURE_MISSING: 'Die Unterschrift der zweiten sorgeberechtigten Person fehlt.',
  SECOND_SIGNATURE_NOT_EXPECTED: 'Es wurde eine zweite Unterschrift gesendet, die nicht erwartet wird. Bitte Personal rufen.',
  SIGNERS_NOT_DIFFERENT: 'Die beiden Sorgeberechtigten müssen verschiedene Personen sein.',
  SIGNATURE_FORMAT_MISSING: 'Das Unterschriftsformat fehlt.',
  SIGNATURE_IMAGE_INVALID: 'Die Unterschrift konnte nicht gelesen werden. Bitte unterschreiben Sie erneut.',
  SIGNED_AT_MISSING: 'Das Datum der Unterschrift fehlt.',
  SIGNED_AT_IN_FUTURE: 'Die Uhrzeit dieses Geräts weicht stark ab. Bitte Personal rufen.',
  PATIENT_MISSING: 'Der Sitzung ist keine Patientenreferenz zugeordnet. Bitte Personal rufen.',
  ORGANIZATION_MISSING: 'Der Sitzung ist keine Einrichtung zugeordnet. Bitte Personal rufen.',
  REVOCATION_CHANGES_NOTHING: 'Bitte wählen Sie mindestens einen Bereich aus, den Sie widerrufen möchten.',
  REVOCATION_GRANTS_NEW_CONSENT: 'Ein Widerruf kann keine neue Einwilligung erteilen. Bitte Personal rufen.',
};

export function describeProblem(p) {
  return PROBLEM_TEXT[p?.code] ?? p?.message ?? 'Unbekanntes Problem.';
}
