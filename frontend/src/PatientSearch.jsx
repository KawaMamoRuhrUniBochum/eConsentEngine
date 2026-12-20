import { useState } from 'react';
import { buildQuery, fullName, germanDate } from './patients.js';

/** Looks a patient up in the hospital system (read only). Choosing one fills patient reference and name of the session. */
export default function PatientSearch({ api, source, onPick }) {
  const [q, setQ] = useState({ caseNumber: '', familyName: '', givenName: '', birthDate: '' });
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const [problem, setProblem] = useState('');
  const [error, setError] = useState(null);
  const [picked, setPicked] = useState(null);
  const set = (k) => (e) => setQ((c) => ({ ...c, [k]: e.target.value }));

  const run = async (e) => {
    e.preventDefault();
    setError(null); setResult(null); setProblem('');
    const b = buildQuery(q);
    if (b.problem) { setProblem(b.problem); return; }
    setBusy(true);
    try { setResult(await api.searchPatients(b.body)); } catch (err) { setError(err); } finally { setBusy(false); }
  };

  const pick = (p) => { setPicked(p); onPick(p); };

  return (
    <section className="panel" data-testid="patient-search">
      <h2>Patient im Krankenhaussystem suchen</h2>
      <p className="muted">Nur Lesen{source ? ` · ${source}` : ''}. Suche mit Fallnummer – oder mit Nachname und Geburtsdatum.</p>
      <form onSubmit={run} className="form-grid">
        <label className="field"><span>Fallnummer</span><input value={q.caseNumber} onChange={set('caseNumber')} autoComplete="off" data-testid="ps-case" /></label>
        <label className="field"><span>Nachname</span><input value={q.familyName} onChange={set('familyName')} autoComplete="off" data-testid="ps-family" /></label>
        <label className="field"><span>Vorname (optional)</span><input value={q.givenName} onChange={set('givenName')} autoComplete="off" data-testid="ps-given" /></label>
        <label className="field"><span>Geburtsdatum</span><input value={q.birthDate} onChange={set('birthDate')} placeholder="29.02.1980" autoComplete="off" data-testid="ps-birth" /></label>
        <button type="submit" className="btn" disabled={busy} data-testid="ps-search">{busy ? 'Suche …' : 'Suchen'}</button>
      </form>
      {problem && <p className="warn" role="alert" data-testid="ps-problem">{problem}</p>}
      {error && (
        <p className="warn" role="alert" data-testid="ps-error">
          Die Suche hat nicht geklappt{error.detail ? `: ${error.detail}` : ` (${error.kind})`}. Die Patientenreferenz kann unten von Hand eingetragen werden.
        </p>
      )}
      {result && result.patients.length === 0 && <p data-testid="ps-none">Kein Treffer. Bitte die Angaben prüfen.</p>}
      {result && result.patients.length > 0 && (
        <table className="table" data-testid="ps-results">
          <thead><tr><th>Name</th><th>Geburtsdatum</th><th>Fallnummer</th><th>Patienten-ID</th><th /></tr></thead>
          <tbody>
            {result.patients.map((p) => (
              <tr key={p.patientRef} data-testid="ps-row">
                <td>{[p.familyName, p.givenName].filter(Boolean).join(', ')}</td>
                <td>{germanDate(p.birthDate)}</td>
                <td>{p.caseNumber ?? '—'}</td>
                <td>{p.patientId}</td>
                <td><button type="button" className="btn primary" onClick={() => pick(p)} data-testid="ps-pick">Übernehmen</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {result?.truncated && <p className="muted" data-testid="ps-truncated">Es gibt weitere Treffer. Bitte genauer suchen.</p>}
      {picked && (
        <p className="ok-text" role="status" data-testid="ps-picked">
          Übernommen: <strong>{fullName(picked)}</strong>, geboren {germanDate(picked.birthDate)}. Bitte die Person am Tablet kurz mit den Angaben abgleichen.
        </p>
      )}
    </section>
  );
}
