import { useMemo, useRef, useState } from 'react';
import { useAuth } from './AuthGate.jsx';
import SignaturePad from './SignaturePad.jsx';
import { Chip, ErrorPanel, PageTitle } from './Common.jsx';
import {
  FUNCTIONS, MAX_FUNCTION, MAX_NAME, OTHER, buildCountersign, countersignReady, describeStaffError, formatDateTime,
  functionChoice,
} from './staff.js';
import { createCountersignMemory, staffFunction } from './storage.js';
import { useLoad } from './useLoad.js';

/** The person who explained the consent signs: name, function, signature. Retries reuse key and time. */
export default function Countersign({ api, id }) {
  const memory = useMemo(() => createCountersignMemory(id), [id]);
  const auth = useAuth();
  // With a login the name is the name of the signed-in account and cannot be changed (the server enforces it too).
  const nameFromAccount = Boolean(auth?.user && auth.user.mode !== 'off');
  const username = auth?.user?.username ?? '';
  const lastFunction = useMemo(() => staffFunction.load(username), [username]);
  const { data: doc, error, loading, reload } = useLoad(() => api.getDocument(id), [id]);
  const [typedName, setName] = useState('');
  const name = nameFromAccount ? auth.user.displayName : typedName;
  const [choice, setChoice] = useState(functionChoice(lastFunction));
  const [other, setOther] = useState(functionChoice(lastFunction) === OTHER ? lastFunction : '');
  const [signed, setSigned] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState(null);
  const [done, setDone] = useState(null);
  const padRef = useRef(null);

  const fn = choice === OTHER ? other : choice;

  if (error) return <main className="page"><ErrorPanel info={describeStaffError(error)} onRetry={reload} /><a href="#/consents">Zur Liste</a></main>;
  if (loading || !doc) return <main className="page"><p role="status">Wird geladen …</p></main>;
  const c = doc.consent;
  const detail = `#/consents/${encodeURIComponent(id)}`;

  if (done || doc.countersignature) {
    const cs = doc.countersignature;
    return (
      <main className="page staffpage">
        <div className="panel ok" data-testid="countersigned">
          <PageTitle>{done ? 'Gegenzeichnung gespeichert' : 'Bereits gegengezeichnet'}</PageTitle>
          {!done && failure && <p className="warn" data-testid="already-note">Ihre Gegenzeichnung wurde nicht gespeichert: Diese Einwilligung wurde inzwischen von jemand anderem gegengezeichnet.</p>}
          <p>{c.patientName || c.patientRef}{cs ? ` – gegengezeichnet von ${cs.signerName}, ${cs.function}` : ''}.</p>
          <p>Die Einwilligung ist vollständig.</p>
          <div className="actions tight">
            <a className="btn primary" href={`${detail}`} data-testid="open-detail">Kopie ansehen und drucken</a>
            <a className="btn" href="#/">Neue Einwilligung</a>
            <a className="btn" href="#/consents">Alle Einwilligungen</a>
          </div>
        </div>
      </main>
    );
  }

  if (c.workflowState !== 'AWAITING_COUNTERSIGNATURE') {
    return (
      <main className="page staffpage">
        <div className="panel error" role="alert"><p>Diese Einwilligung kann nicht gegengezeichnet werden (Status {c.status}).</p><a href={detail}>Details</a></div>
      </main>
    );
  }

  const ready = countersignReady({ name, fn, signed }) && name.trim().length <= MAX_NAME && fn.trim().length <= MAX_FUNCTION;

  const submit = async () => {
    setBusy(true);
    setFailure(null);
    try {
      staffFunction.save(username, fn.trim());
      const a = memory.attempt();
      const r = await api.countersign(id, buildCountersign({
        name, fn, signatureBase64: padRef.current.toPngBase64(), signedAt: a.signedAt, idempotencyKey: a.idempotencyKey,
      }));
      memory.reset();
      setDone(r);
      reload(true);
    } catch (e) {
      if (e?.kind === 'rejected') memory.reset(); // nothing stored: the next try gets a fresh key and time
      if (e?.kind === 'conflict') reload(true);
      setFailure(describeStaffError(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="page staffpage" data-testid="countersign-page">
      <PageTitle>Gegenzeichnung</PageTitle>
      <p>Einwilligung von <strong>{c.patientName || c.patientRef}</strong> ({c.patientRef}), unterschrieben am {formatDateTime(c.signedAt)}. <Chip tone="wait">Wartet auf Gegenzeichnung</Chip></p>
      <p><a href={detail} target="_blank" rel="noreferrer">Text der Einwilligung ansehen</a></p>

      <div className="panel">
        <p>Mit meiner Unterschrift bestätige ich, dass ich die Patientin / den Patienten über den Inhalt der Einwilligung aufgeklärt habe.</p>
        <label className="field">
          <span>Name der aufklärenden Person{nameFromAccount ? ' (aus Ihrem Konto)' : ''}</span>
          <input value={name} onChange={(e) => setName(e.target.value)} autoComplete="off" maxLength={MAX_NAME} readOnly={nameFromAccount} data-testid="cs-name" />
        </label>
        <label className="field">
          <span>Funktion</span>
          <select value={choice} onChange={(e) => setChoice(e.target.value)} data-testid="cs-function">
            <option value="">Bitte wählen</option>
            {FUNCTIONS.map((f) => <option key={f} value={f}>{f}</option>)}
            <option value={OTHER}>Andere …</option>
          </select>
        </label>
        {choice === OTHER && (
          <label className="field">
            <span>Funktion (Freitext)</span>
            <input value={other} onChange={(e) => setOther(e.target.value)} maxLength={MAX_FUNCTION} autoComplete="off" data-testid="cs-function-other" />
          </label>
        )}
        <SignaturePad ref={padRef} onChange={setSigned} disabled={busy} label="Unterschriftenfeld der aufklärenden Person" />
        <div className="actions tight">
          <button type="button" className="btn" onClick={() => padRef.current?.undo()} disabled={busy}>Letzten Strich entfernen</button>
          <button type="button" className="btn" onClick={() => padRef.current?.clear()} disabled={busy}>Löschen</button>
        </div>
      </div>

      <ErrorPanel info={failure} onRetry={submit} />
      <div className="actions">
        <a className="btn" href="#/consents">Später</a>
        <button type="button" className="btn primary" disabled={!ready || busy} onClick={submit} data-testid="cs-submit">
          {busy ? 'Wird gespeichert …' : 'Gegenzeichnen'}
        </button>
      </div>
    </main>
  );
}
