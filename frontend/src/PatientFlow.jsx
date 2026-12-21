import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import Html from './Html.jsx';
import RevocationFlow, { RevocationDone } from './RevocationFlow.jsx';
import SignaturePad from './SignaturePad.jsx';
import {
  NO, YES, blockers, buildSubmission, describeProblem, excerpt, firstOpenQuestion, progress, sanitizeDraft,
} from './answers.js';
import { germanDate } from './patients.js';
import { createSessionMemory } from './storage.js';
import { answeredOf, questionsLeft, t } from './strings.js';

/** Maps a failed call to what the patient sees. */
function describeError(e) {
  switch (e?.kind) {
    case 'expired': return { text: t.expired };
    case 'not_found': return { text: t.notFound };
    case 'conflict': return { text: t.conflict };
    case 'network': return { text: t.networkError, retry: true };
    case 'server': return { text: t.serverError, retry: true };
    case 'rejected': return { text: t.rejected, items: (e.problems ?? []).map(describeProblem) };
    default: return { text: t.unknownError };
  }
}

function DocHeader({ form }) {
  return (
    <header className="doc-header">
      <Html html={form.titleHtml} />
      <Html html={form.headerHtml} />
    </header>
  );
}

function Check() {
  return <svg className="ico" viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>;
}
function Cross() {
  return <svg className="ico" viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6L6 18" /></svg>;
}

function Question({ block, answer, onAnswer }) {
  const declinedRequired = block.mandatory && answer === NO;
  return (
    <section
      className="block q"
      data-key={block.moduleKey}
      data-state={answer ? (declinedRequired ? 'blocked' : answer.toLowerCase()) : 'open'}
    >
      <Html html={block.titleHtml} />
      <Html html={block.textHtml} />
      {block.mandatory && <p className="badge">{t.required}</p>}
      <div className="answers" role="radiogroup" aria-label={`Antwort: ${block.moduleName}`}>
        <button type="button" role="radio" aria-checked={answer === YES} className="btn ans yes" onClick={() => onAnswer(block.moduleKey, YES)}>
          <Check />{t.yes}
        </button>
        <button type="button" role="radio" aria-checked={answer === NO} className="btn ans no" onClick={() => onAnswer(block.moduleKey, NO)}>
          <Cross />{t.no}
        </button>
      </div>
      {declinedRequired && <p className="warn" role="alert">{t.requiredDeclined}</p>}
    </section>
  );
}

export default function PatientFlow({ sessionId, api }) {
  const memory = useMemo(() => createSessionMemory(sessionId), [sessionId]);
  const [phase, setPhase] = useState('loading'); // loading | error | welcome | form | review | sign | done
  const [form, setForm] = useState(null);
  const [loadError, setLoadError] = useState(null);
  const [answers, setAnswers] = useState({});
  const [result, setResult] = useState(null);
  const [name, setName] = useState(() => memory.getName());
  const [signed, setSigned] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState(null);
  const [scrollKey, setScrollKey] = useState(null);
  const padRef = useRef(null);
  const headingRef = useRef(null);

  const load = useCallback(async () => {
    const saved = memory.loadResult();
    if (saved) {
      setResult(saved);
      setPhase('done');
      return;
    }
    setPhase('loading');
    setLoadError(null);
    try {
      const f = await api.getForm(sessionId);
      setForm(f);
      setName((n) => (n && n.trim() ? n : f.patientName ?? ''));
      setAnswers(sanitizeDraft(f.blocks, memory.loadDraft()));
      // someone else's name on the tablet must be noticed before anything is signed
      setPhase(f.patientName && !memory.identityConfirmed() ? 'identity' : f.revocation ? 'revocation' : 'welcome');
    } catch (e) {
      setLoadError(describeError(e));
      setPhase('error');
    }
  }, [api, memory, sessionId]);

  useEffect(() => { load(); }, [load]);

  // A new page starts at the top with the heading focused (screen readers announce it); returning to a
  // question from the review scrolls to that question instead.
  useEffect(() => {
    if (scrollKey) {
      const el = document.querySelector(`[data-key="${CSS.escape(scrollKey)}"]`);
      if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' });
      setScrollKey(null);
      return;
    }
    window.scrollTo(0, 0);
    headingRef.current?.focus({ preventScroll: true });
  }, [phase]); // eslint-disable-line react-hooks/exhaustive-deps

  const blocks = form?.blocks ?? [];
  const prog = progress(blocks, answers);
  const open = blockers(blocks, answers);
  const openCount = open.length;

  const setAnswer = (key, value) => {
    const next = { ...answers, [key]: value };
    setAnswers(next);
    memory.saveDraft(next);
    memory.resetAttempt(); // a changed answer is a new submission, with a new key
  };

  const goReview = () => {
    if (open.length > 0) {
      const target = firstOpenQuestion(blocks, answers) ?? open[0].moduleKey;
      document.querySelector(`[data-key="${CSS.escape(target)}"]`)?.scrollIntoView({ block: 'center', behavior: 'smooth' });
      return;
    }
    setPhase('review');
  };

  const submit = async () => {
    setSubmitting(true);
    setSubmitError(null);
    try {
      memory.setName(name);
      const attempt = memory.attempt();
      const body = buildSubmission({
        blocks, answers, signerName: name, signatureBase64: padRef.current.toPngBase64(),
        signedAt: attempt.signedAt, idempotencyKey: attempt.idempotencyKey,
      });
      const r = await api.submit(sessionId, body);
      memory.saveResult(r);
      memory.clearDraft();
      setResult(r);
      setPhase('done');
    } catch (e) {
      if (e?.kind === 'rejected') memory.resetAttempt(); // nothing was stored, the next try gets a fresh time and key
      setSubmitError(describeError(e));
    } finally {
      setSubmitting(false);
    }
  };

  const heading = (text) => <h1 ref={headingRef} tabIndex={-1} className="page-title">{text}</h1>;

  if (phase === 'loading') return <main className="page center"><p role="status">{t.loading}</p></main>;

  if (phase === 'error') {
    return (
      <main className="page center">
        <div className="panel" role="alert">
          <p>{loadError?.text}</p>
          {loadError?.retry && <button type="button" className="btn primary" onClick={load}>{t.retry}</button>}
        </div>
      </main>
    );
  }

  if (phase === 'revocation') return <RevocationFlow sessionId={sessionId} api={api} form={form} />;

  if (phase === 'done' && result?.revocation) return <RevocationDone result={result} />;

  if (phase === 'done') {
    const ok = result?.status === 'READY';
    return (
      <main className="page center" data-phase="done">
        <div className="panel done">
          <svg className="ico big ok" viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>
          {heading(t.thanks)}
          <p>{ok ? t.thanksLead : t.thanksCheck}</p>
          <p className="muted">{t.copyHint}</p>
          {ok && result?.consentId && (
            <div className="handover" data-testid="handover">
              <p><strong>Bitte geben Sie das Gerät jetzt an das Personal zurück.</strong></p>
              <a className="btn small" href={`#/consents/${encodeURIComponent(result.consentId)}/countersign`} data-testid="handover-link">Nur für Personal: Gegenzeichnung</a>
            </div>
          )}
          {result?.consentId && <p className="ref" data-testid="reference">Referenz: {result.consentId.slice(0, 8)}</p>}
        </div>
      </main>
    );
  }

  if (phase === 'identity' || phase === 'identity_no') {
    const born = form.patientBirthDate ? germanDate(form.patientBirthDate) : '';
    if (phase === 'identity_no') {
      return (
        <main className="page" data-phase="identity_no">
          <DocHeader form={form} />
          <div className="panel">
            {heading(t.identityNoTitle)}
            <p>{t.identityNoText}</p>
            <button type="button" className="btn large" onClick={() => setPhase('identity')}>{t.identityBack}</button>
          </div>
        </main>
      );
    }
    return (
      <main className="page" data-phase="identity">
        <DocHeader form={form} />
        <div className="panel">
          {heading(t.identityTitle)}
          <p>{t.identityLead}</p>
          <p className="identity" data-testid="identity-person"><strong>{form.patientName}</strong>{born && <>, {t.identityBorn} <strong>{born}</strong></>}</p>
          <div className="actions">
            <button type="button" className="btn primary large" data-testid="identity-yes"
              onClick={() => { memory.setIdentityConfirmed(); setPhase(form.revocation ? 'revocation' : 'welcome'); }}>{t.identityYes}</button>
            <button type="button" className="btn large" data-testid="identity-no" onClick={() => setPhase('identity_no')}>{t.identityNo}</button>
          </div>
        </div>
      </main>
    );
  }

  if (phase === 'welcome') {
    return (
      <main className="page" data-phase="welcome">
        <DocHeader form={form} />
        <div className="panel">
          {heading(t.appName)}
          <p>{t.welcomeLead}</p>
          <p className="muted">{t.welcomeHelp}</p>
          <button type="button" className="btn primary large" onClick={() => setPhase('form')}>{t.start}</button>
        </div>
      </main>
    );
  }

  if (phase === 'form') {
    const declinedRequired = open.some((o) => o.reason === 'mandatory_declined');
    return (
      <main className="page with-bar" data-phase="form">
        <h1 ref={headingRef} tabIndex={-1} className="sr-only">{t.appName}</h1>
        <DocHeader form={form} />
        {blocks.map((b) => (b.type === 'QUESTION'
          ? <Question key={b.moduleKey} block={b} answer={answers[b.moduleKey]} onAnswer={setAnswer} />
          : (
            <section key={b.moduleKey} className="block info" data-key={b.moduleKey}>
              <Html html={b.titleHtml} />
              <Html html={b.textHtml} />
            </section>
          )))}
        <footer className="bar">
          <div className="bar-info">
            <div className="progress" role="progressbar" aria-valuemin={0} aria-valuemax={prog.total} aria-valuenow={prog.answered}>
              <span style={{ width: `${prog.total ? (100 * prog.answered) / prog.total : 0}%` }} />
            </div>
            <p aria-live="polite" data-testid="progress-text">
              {answeredOf(prog.answered, prog.total)}
              {openCount > 0 && !declinedRequired && ` · ${questionsLeft(openCount)}`}
              {declinedRequired && ' · Eine erforderliche Einwilligung fehlt'}
            </p>
          </div>
          <button type="button" className={`btn primary ${openCount > 0 ? 'soft' : ''}`} onClick={goReview}>
            {openCount > 0 ? 'Zur offenen Frage' : t.next}
          </button>
        </footer>
      </main>
    );
  }

  if (phase === 'review') {
    const questions = blocks.filter((b) => b.type === 'QUESTION');
    return (
      <main className="page" data-phase="review">
        {heading(t.review)}
        <p>{t.reviewLead}</p>
        <ul className="review">
          {questions.map((q) => (
            <li key={q.moduleKey} data-state={answers[q.moduleKey]?.toLowerCase()}>
              <span className="review-text">{excerpt(q.textHtml, 150)}</span>
              <span className={`pill ${answers[q.moduleKey] === YES ? 'yes' : 'no'}`}>
                {answers[q.moduleKey] === YES ? <Check /> : <Cross />}
                {answers[q.moduleKey] === YES ? 'Ja' : 'Nein'}
              </span>
              <button type="button" className="btn link" onClick={() => { setScrollKey(q.moduleKey); setPhase('form'); }}>{t.change}</button>
            </li>
          ))}
        </ul>
        <div className="actions">
          <button type="button" className="btn" onClick={() => setPhase('form')}>{t.back}</button>
          <button type="button" className="btn primary" onClick={() => setPhase('sign')}>{t.toSignature}</button>
        </div>
      </main>
    );
  }

  // phase === 'sign'
  const nameOk = name.trim().length >= 2;
  const ready = nameOk && signed && !submitting;
  return (
    <main className="page" data-phase="sign">
      {heading(t.signTitle)}
      <p>{t.signLead}</p>
      <label className="field">
        <span>{t.nameLabel}</span>
        <input
          type="text" value={name} autoComplete="off" autoCapitalize="words" spellCheck="false"
          onChange={(e) => setName(e.target.value)} disabled={submitting}
        />
      </label>
      <p className="muted">Datum: {new Date().toLocaleDateString('de-DE')}</p>
      <SignaturePad ref={padRef} onChange={setSigned} disabled={submitting} label="Unterschriftenfeld" />
      <div className="actions tight">
        <button type="button" className="btn" onClick={() => padRef.current?.undo()} disabled={submitting}>{t.undo}</button>
        <button type="button" className="btn" onClick={() => padRef.current?.clear()} disabled={submitting}>{t.clear}</button>
      </div>
      {submitError && (
        <div className="panel error" role="alert" data-testid="submit-error">
          <p>{submitError.text}</p>
          {submitError.items?.length > 0 && <ul>{submitError.items.map((m, i) => <li key={i}>{m}</li>)}</ul>}
        </div>
      )}
      {form.patientName && name === form.patientName && <p className="muted" data-testid="name-prefilled">Ihr Name wurde von der Aufnahme übernommen. Bitte prüfen Sie ihn; Sie können ihn ändern.</p>}
      {!ready && !submitting && <p className="muted" aria-live="polite">{!nameOk ? 'Bitte tragen Sie Ihren Namen ein.' : 'Bitte unterschreiben Sie im Feld.'}</p>}
      <div className="actions">
        <button type="button" className="btn" onClick={() => setPhase('review')} disabled={submitting}>{t.back}</button>
        <button type="button" className="btn primary" disabled={!ready} onClick={submit}>
          {submitting ? t.sending : submitError?.retry ? t.retry : t.submit}
        </button>
      </div>
    </main>
  );
}
