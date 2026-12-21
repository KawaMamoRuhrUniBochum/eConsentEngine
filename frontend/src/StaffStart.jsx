import { useEffect, useState } from 'react';
import { createSessionMemory, staffMemory } from './storage.js';
import PatientSearch from './PatientSearch.jsx';
import { GUARDIAN_NOTICE, ageYears, describeAgeNote, describeAgeRange, describeConsentStatus, fullName, germanDate, parseBirthDate } from './patients.js';

/** Staff side: pick a form version, enter the patient reference, start a session, hand over the tablet. */
export default function StaffStart({ api, apiBase }) {
  const saved = staffMemory.load();
  const [versions, setVersions] = useState(null);
  const [loadError, setLoadError] = useState(null);
  const [f, setF] = useState({
    formVersionId: saved.formVersionId ?? '',
    patientRef: '',
    patientName: '',
    patientBirthDate: '', // as typed by staff (dd.mm.yyyy) or taken over from the lookup
    organizationRef: saved.organizationRef ?? 'Organization/',
    institutionName: saved.institutionName ?? '',
    guardianCount: '', // '1' or '2', chosen by staff for a form signed by legal representatives; no default
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [started, setStarted] = useState(null);
  const [copied, setCopied] = useState(false);
  const [lookup, setLookup] = useState({ enabled: false, source: '' });

  useEffect(() => {
    let alive = true;
    api.listFormVersions()
      .then((v) => {
        if (!alive) return;
        setVersions(v);
        setF((cur) => (v.some((x) => x.id === cur.formVersionId) || v.length === 0 ? cur : { ...cur, formVersionId: v[0].id }));
      })
      .catch((e) => alive && setLoadError(e));
    return () => { alive = false; };
  }, [api]);

  useEffect(() => {
    let alive = true;
    api.patientConfig?.().then((c) => alive && setLookup({ enabled: Boolean(c?.enabled), source: c?.source ?? '' })).catch(() => {});
    return () => { alive = false; };
  }, [api]);

  // Pre-check: is there already a consent of this patient for this form? Advice only, a failure never blocks the start.
  const [precheck, setPrecheck] = useState(null);
  useEffect(() => {
    const ref = f.patientRef.trim();
    setPrecheck(null);
    if (ref.length < 3 || !f.formVersionId || !api.consentStatus) return undefined;
    let alive = true;
    const timer = setTimeout(() => {
      api.consentStatus(ref, f.formVersionId)
        .then((r) => alive && setPrecheck(describeConsentStatus(r)))
        .catch((e) => alive && e?.kind !== 'unauthenticated' && setPrecheck({ tone: 'muted', text: 'Prüfung nicht möglich.' }));
    }, 400);
    return () => { alive = false; clearTimeout(timer); };
  }, [api, f.patientRef, f.formVersionId]);

  const birthIso = f.patientBirthDate.trim() ? parseBirthDate(f.patientBirthDate) : null;
  const birthProblem = f.patientBirthDate.trim() !== '' && !birthIso;
  const age = birthIso ? ageYears(birthIso) : null;
  const chosen = (versions ?? []).find((x) => x.id === f.formVersionId);
  const ageNote = chosen ? describeAgeNote(chosen, age) : null;
  const guardianForm = chosen?.signerRole === 'GUARDIAN';

  const set = (k) => (e) => setF((cur) => ({ ...cur, [k]: e.target.value }));
  const complete = f.formVersionId && f.patientRef.trim() && f.organizationRef.trim() && f.institutionName.trim() && !birthProblem
    && (!guardianForm || f.guardianCount === '1' || f.guardianCount === '2');

  const start = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const s = await api.startSession({
        formVersionId: f.formVersionId,
        patientRef: f.patientRef.trim(),
        organizationRef: f.organizationRef.trim(),
        patientName: f.patientName.trim(),
        ...(birthIso ? { patientBirthDate: birthIso } : {}),
        institutionName: f.institutionName.trim(),
        ...(guardianForm ? { guardianCount: Number(f.guardianCount) } : {}),
      });
      staffMemory.save({ formVersionId: f.formVersionId, organizationRef: f.organizationRef.trim(), institutionName: f.institutionName.trim() });
      // for a guardian form the name is the child's: it must not appear as the name of the signer
      if (f.patientName.trim() && !guardianForm) createSessionMemory(s.sessionId).setName(f.patientName.trim());
      setF((cur) => ({ ...cur, guardianCount: '' })); // the next session needs a new decision
      setStarted({ ...s, link: `${location.origin}${location.pathname}#/s/${s.sessionId}` });
      setCopied(false);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(started.link);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  };

  return (
    <main className="page staff">
      <h1 className="page-title">Einwilligung starten</h1>
      <p className="muted">Mitarbeiteransicht. Server: <code>{apiBase}</code></p>

      {loadError && (
        <div className="panel error" role="alert" data-testid="staff-load-error">
          <p>Der Server ist nicht erreichbar oder antwortet nicht ({loadError.kind}).</p>
          <p className="muted">Läuft das Backend auf {apiBase}? Die Seite muss über http://localhost:5173 geöffnet sein (CORS).</p>
        </div>
      )}

      {versions && versions.length === 0 && (
        <div className="panel error" role="alert"><p>Es gibt noch keine aktive Formularversion. Laden Sie zuerst Template und Profil hoch (POST /form-versions).</p></div>
      )}

      {lookup.enabled && (
        <PatientSearch api={api} source={lookup.source} onPick={(p) => setF((cur) => ({ ...cur, patientRef: p.patientRef, patientName: fullName(p), patientBirthDate: p.birthDate ? germanDate(p.birthDate) : '' }))} />
      )}

      <form onSubmit={start} className="panel form-grid">
        <label className="field">
          <span>Formularversion</span>
          <select value={f.formVersionId} onChange={(e) => setF((cur) => ({ ...cur, formVersionId: e.target.value, guardianCount: '' }))} disabled={!versions?.length}>
            {(versions ?? []).map((v) => <option key={v.id} value={v.id}>{v.templateKey}{describeAgeRange(v) ? ` (${describeAgeRange(v)})` : ''}{v.signerRole === 'GUARDIAN' ? ' – Sorgeberechtigte' : ''}</option>)}
          </select>
        </label>
        {ageNote && <p className={ageNote.tone === 'warn' ? 'warn' : 'muted'} role="status" data-testid="age-note" data-tone={ageNote.tone}>{ageNote.text}</p>}
        {guardianForm && (
          <fieldset className="panel" data-testid="guardian-notice">
            <legend>Unterschrift der Sorgeberechtigten</legend>
            {GUARDIAN_NOTICE.map((p, i) => <p key={i}>{p}</p>)}
            <label className="choice"><input type="radio" name="guardianCount" value="1" checked={f.guardianCount === '1'} onChange={set('guardianCount')} data-testid="guardian-count-1" /> Eine sorgeberechtigte Person unterschreibt</label>
            <label className="choice"><input type="radio" name="guardianCount" value="2" checked={f.guardianCount === '2'} onChange={set('guardianCount')} data-testid="guardian-count-2" /> Beide Sorgeberechtigten unterschreiben</label>
          </fieldset>
        )}
        <label className="field">
          <span>Patientenreferenz</span>
          <input value={f.patientRef} onChange={set('patientRef')} placeholder="Patient/123456" autoComplete="off" />
        </label>
        {precheck && (
          <div role="status" data-testid="precheck" data-tone={precheck.tone}>
            <p className={precheck.tone === 'warn' ? 'warn' : 'muted'}>{precheck.text}</p>
            {precheck.modules.length > 0 && (
              <ul className="muted" data-testid="precheck-modules">
                {precheck.modules.map((m) => <li key={m.name} data-state={m.state}>{m.name}: {m.label}</li>)}
              </ul>
            )}
          </div>
        )}
        <label className="field">
          <span>{guardianForm ? 'Name der Person, für die die Einwilligung gilt (z. B. das Kind; erscheint bei der Bestätigung am Tablet)' : 'Name der Patientin / des Patienten (optional, füllt das Namensfeld vor)'}</span>
          <input value={f.patientName} onChange={set('patientName')} autoComplete="off" />
        </label>
        <label className="field">
          <span>Geburtsdatum (TT.MM.JJJJ; erscheint bei der Bestätigung am Tablet und prüft das Alter)</span>
          <input value={f.patientBirthDate} onChange={set('patientBirthDate')} placeholder="29.02.1980" autoComplete="off" data-testid="staff-birth" />
        </label>
        {birthProblem && <p className="warn" role="alert" data-testid="birth-problem">Das Geburtsdatum ist kein gültiges Datum (zum Beispiel 29.02.1980).</p>}
        <label className="field">
          <span>Einrichtung (Referenz)</span>
          <input value={f.organizationRef} onChange={set('organizationRef')} placeholder="Organization/hospital-123" autoComplete="off" />
        </label>
        <label className="field">
          <span>Name der Einrichtung (erscheint im Text)</span>
          <input value={f.institutionName} onChange={set('institutionName')} autoComplete="off" />
        </label>
        {error && (
          <p className="warn" role="alert" data-testid="staff-error">
            Die Sitzung konnte nicht gestartet werden{error.detail ? `: ${error.detail}` : ` (${error.kind})`}
          </p>
        )}
        <button type="submit" className="btn primary" disabled={!complete || busy}>{busy ? 'Wird gestartet …' : 'Sitzung starten'}</button>
      </form>

      {started && (
        <div className="panel ok" data-testid="started">
          <h2>Sitzung gestartet</h2>
          <p>Gültig bis {new Date(started.expiresAt).toLocaleString('de-DE')}.</p>
          <p><code className="link" data-testid="session-link">{started.link}</code></p>
          <div className="actions tight">
            <button type="button" className="btn primary" onClick={() => { location.hash = `#/s/${started.sessionId}`; }}>Auf diesem Tablet öffnen</button>
            <button type="button" className="btn" onClick={copy}>{copied ? 'Kopiert' : 'Link kopieren'}</button>
          </div>
        </div>
      )}
    </main>
  );
}
