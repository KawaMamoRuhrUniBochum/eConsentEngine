import { useMemo, useRef, useState } from 'react';
import SignaturePad from './SignaturePad.jsx';
import { buildSubmission, describeProblem } from './answers.js';
import { revocationAnswers, readableName, revokesAll, statement, withdrawable } from './revocation.js';
import { createSessionMemory } from './storage.js';

function describeError(e) {
  switch (e?.kind) {
    case 'expired': return { text: 'Diese Sitzung ist abgelaufen. Bitte das Personal rufen.' };
    case 'conflict': return { text: 'Für diese Sitzung wurde bereits etwas abgegeben oder sie wurde abgebrochen.' };
    case 'network': return { text: 'Keine Verbindung zum Server. Ihre Auswahl ist noch da, bitte erneut versuchen.', retry: true };
    case 'server': return { text: 'Der Server hat ein Problem gemeldet. Bitte erneut versuchen.', retry: true };
    case 'rejected': return { text: 'Der Widerruf wurde nicht angenommen:', items: (e.problems ?? []).map(describeProblem) };
    default: return { text: 'Es ist ein Fehler aufgetreten. Bitte das Personal rufen.' };
  }
}

/** What the patient sees after a stored Widerruf (also after a reload of the tablet page). */
export function RevocationDone({ result: r }) {
  return (
    <main className="page center" data-phase="done" data-testid="revocation-done">
      <div className="panel done">
        <svg className="ico big ok" viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>
        <h1 className="page-title">Ihr Widerruf wurde gespeichert</h1>
        <p>Er gilt für die Zukunft. Die Mitarbeiterin / der Mitarbeiter bestätigt ihn jetzt mit einer Gegenzeichnung.</p>
        {r?.consentId && (
          <div className="handover" data-testid="handover">
            <p><strong>Bitte geben Sie das Gerät jetzt an das Personal zurück.</strong></p>
            <a className="btn small" href={`#/consents/${encodeURIComponent(r.consentId)}/countersign`} data-testid="handover-link">Nur für Personal: Gegenzeichnung</a>
          </div>
        )}
        {r?.consentId && <p className="ref" data-testid="reference">Referenz: {r.consentId.slice(0, 8)}</p>}
      </div>
    </main>
  );
}

/**
 * The patient's side of a Widerruf: choose what to withdraw, read the sentence, sign.
 * Shown by PatientFlow when the session is a revocation (the form carries `revocation`).
 */
export default function RevocationFlow({ sessionId, api, form }) {
  const memory = useMemo(() => createSessionMemory(sessionId), [sessionId]);
  const rev = form.revocation;
  const options = useMemo(() => withdrawable(form.blocks, rev.acceptedModuleKeys), [form, rev]);
  const [picked, setPicked] = useState([]);
  const [phase, setPhase] = useState('choose'); // choose | sign | done
  const [name, setName] = useState(() => memory.getName() || form.patientName || '');
  const [signed, setSigned] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [result, setResult] = useState(() => memory.loadResult());
  const padRef = useRef(null);

  const names = options.filter((o) => picked.includes(o.moduleKey)).map(readableName);
  const all = revokesAll(rev.acceptedModuleKeys, picked);
  const text = statement({ originalSignedAt: rev.originalSignedAt, originalConsentId: rev.originalConsentId, names, all });

  const toggle = (key) => setPicked((cur) => (cur.includes(key) ? cur.filter((k) => k !== key) : [...cur, key]));

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      memory.setName(name);
      const attempt = memory.attempt();
      const body = buildSubmission({
        blocks: form.blocks, answers: revocationAnswers(form.blocks, rev.acceptedModuleKeys, picked), signerName: name,
        signatureBase64: padRef.current.toPngBase64(), dynamics: padRef.current.dynamics(), signedAt: attempt.signedAt, idempotencyKey: attempt.idempotencyKey,
      });
      const r = await api.submit(sessionId, body);
      const stored = { ...r, revocation: true };
      memory.saveResult(stored);
      setResult(stored);
      setPhase('done');
    } catch (e) {
      if (e?.kind === 'rejected') memory.resetAttempt();
      setError(describeError(e));
    } finally {
      setBusy(false);
    }
  };

  if (result || phase === 'done') return <RevocationDone result={result} />;

  if (phase === 'choose') {
    return (
      <main className="page" data-phase="revoke-choose">
        <h1 className="page-title">Widerruf Ihrer Einwilligung</h1>
        <p>Sie haben am {text.lead.match(/vom (\d\d\.\d\d\.\d{4})/)?.[1] ?? 'früher'} eingewilligt. Wählen Sie, was Sie widerrufen möchten. Der Widerruf gilt für die Zukunft.</p>
        <div className="actions tight">
          <button type="button" className="btn" onClick={() => setPicked(options.map((o) => o.moduleKey))} data-testid="revoke-all">Alles widerrufen</button>
          <button type="button" className="btn" onClick={() => setPicked([])} data-testid="revoke-none">Auswahl löschen</button>
        </div>
        <ul className="review" data-testid="revoke-options">
          {options.map((o) => (
            <li key={o.moduleKey} data-state={picked.includes(o.moduleKey) ? 'no' : 'yes'}>
              <label className="check">
                <input type="checkbox" checked={picked.includes(o.moduleKey)} onChange={() => toggle(o.moduleKey)} data-testid="revoke-option" data-key={o.moduleKey} />
                <span className="review-text">{readableName(o)}</span>
              </label>
              <span className={`pill ${picked.includes(o.moduleKey) ? 'no' : 'yes'}`}>{picked.includes(o.moduleKey) ? 'Wird widerrufen' : 'Bleibt bestehen'}</span>
            </li>
          ))}
        </ul>
        <div className="panel" data-testid="revoke-statement">
          <p>{picked.length === 0 ? 'Bitte wählen Sie mindestens einen Bereich aus.' : text.lead}</p>
          {picked.length > 0 && !all && <ul>{text.names.map((n) => <li key={n}>{n}</li>)}</ul>}
          {picked.length > 0 && text.closing.map((c) => <p key={c}>{c}</p>)}
        </div>
        <div className="actions">
          <button type="button" className="btn primary" disabled={picked.length === 0} onClick={() => setPhase('sign')} data-testid="revoke-continue">Weiter zur Unterschrift</button>
        </div>
      </main>
    );
  }

  const nameOk = name.trim().length >= 2;
  const ready = nameOk && signed && !busy;
  return (
    <main className="page" data-phase="revoke-sign">
      <h1 className="page-title">Widerruf unterschreiben</h1>
      <div className="panel" data-testid="revoke-statement-sign">
        <p>{text.lead}</p>
        {!all && <ul>{text.names.map((n) => <li key={n}>{n}</li>)}</ul>}
        {text.closing.map((c) => <p key={c}>{c}</p>)}
      </div>
      <label className="field">
        <span>Ihr Name</span>
        <input type="text" value={name} autoComplete="off" autoCapitalize="words" spellCheck="false" onChange={(e) => setName(e.target.value)} disabled={busy} data-testid="revoke-name" />
      </label>
      {form.patientName && name === form.patientName && <p className="muted" data-testid="name-prefilled">Ihr Name wurde von der Aufnahme übernommen. Bitte prüfen Sie ihn; Sie können ihn ändern.</p>}
      <p className="muted">Datum: {new Date().toLocaleDateString('de-DE')}</p>
      <SignaturePad ref={padRef} onChange={setSigned} disabled={busy} dynamics={form?.signatureDynamics} label="Unterschriftenfeld" />
      <div className="actions tight">
        <button type="button" className="btn" onClick={() => padRef.current?.undo()} disabled={busy}>Rückgängig</button>
        <button type="button" className="btn" onClick={() => padRef.current?.clear()} disabled={busy}>Löschen</button>
      </div>
      {error && (
        <div className="panel error" role="alert" data-testid="submit-error">
          <p>{error.text}</p>
          {error.items?.length > 0 && <ul>{error.items.map((m, i) => <li key={i}>{m}</li>)}</ul>}
        </div>
      )}
      <div className="actions">
        <button type="button" className="btn" onClick={() => setPhase('choose')} disabled={busy}>Zurück</button>
        <button type="button" className="btn primary" disabled={!ready} onClick={submit} data-testid="revoke-submit">{busy ? 'Wird gesendet …' : 'Widerruf absenden'}</button>
      </div>
    </main>
  );
}
