import { useEffect, useState } from 'react';
import { useCan } from './AuthGate.jsx';
import { Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { describeStaffError, formatDateTime, workflowInfo } from './staff.js';
import { useLoad } from './useLoad.js';

const FILTERS = [
  { value: '', label: 'Alle' },
  { value: 'AWAITING_COUNTERSIGNATURE', label: 'Wartet auf Gegenzeichnung' },
  { value: 'COMPLETE', label: 'Vollständig' },
  { value: 'NEEDS_ATTENTION', label: 'Fehler' },
];

/** All consents, newest first, with filter and search. Refreshes itself every 30 seconds. */
export default function ConsentList({ api }) {
  const canCountersign = useCan('DOCTOR');
  const [state, setState] = useState('');
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  useEffect(() => { const h = setTimeout(() => setQ(text), 250); return () => clearTimeout(h); }, [text]);
  const { data, error, loading, reload } = useLoad(() => api.listConsents({ state, q, limit: 500 }), [state, q], 30000);

  return (
    <main className="page wide staffpage">
      <PageTitle>Einwilligungen</PageTitle>
      <div className="toolbar no-print">
        <div className="filters" role="group" aria-label="Filter">
          {FILTERS.map((f) => (
            <button key={f.value} type="button" className={`btn small ${state === f.value ? 'primary' : ''}`}
              aria-pressed={state === f.value} onClick={() => setState(f.value)} data-testid={`filter-${f.value || 'all'}`}>{f.label}</button>
          ))}
        </div>
        <input type="search" className="search" placeholder="Suche: Name, Patientenreferenz, Nummer" value={text}
          onChange={(e) => setText(e.target.value)} aria-label="Suche" data-testid="search" />
        <button type="button" className="btn small" onClick={() => reload()}>Aktualisieren</button>
      </div>

      {error && <ErrorPanel info={describeStaffError(error)} onRetry={() => reload()} />}
      {loading && !data && <p role="status">Wird geladen …</p>}
      {data && data.length === 0 && <p className="panel" data-testid="empty">Keine Einwilligungen gefunden.</p>}
      {data && data.length > 0 && (
        <div className="tablewrap">
          <table className="list" data-testid="consent-table">
            <thead>
              <tr><th>Patient</th><th>Formular</th><th>Unterschrift Patient</th><th>Gegenzeichnung</th><th>Status</th><th><span className="sr-only">Aktionen</span></th></tr>
            </thead>
            <tbody>
              {data.map((c) => {
                const w = workflowInfo(c.workflowState);
                return (
                  <tr key={c.id} data-testid="consent-row" data-state={c.workflowState}>
                    <td><a href={`#/consents/${encodeURIComponent(c.id)}`}><strong>{c.patientName || c.patientRef || '—'}</strong></a><br /><span className="muted">{c.patientRef}</span></td>
                    <td className="muted">{c.templateKey}</td>
                    <td>{formatDateTime(c.signedAt)}</td>
                    <td>{c.countersignedAt ? <>{formatDateTime(c.countersignedAt)}<br /><span className="muted">{c.countersignerName}</span></> : '—'}</td>
                    <td><Chip tone={w.tone}>{w.label}</Chip>{c.revokesConsentId && <> <Chip tone="bad" testid="row-revocation">Widerruf</Chip></>}{c.revocationConsentId && <> <Chip tone="bad" testid="row-revoked">widerrufen</Chip></>}</td>
                    <td className="rowactions">
                      {canCountersign && c.workflowState === 'AWAITING_COUNTERSIGNATURE' && (
                        <a className="btn small primary" href={`#/consents/${encodeURIComponent(c.id)}/countersign`}>Gegenzeichnen</a>
                      )}
                      <a className="btn small" href={`#/consents/${encodeURIComponent(c.id)}`}>Öffnen</a>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </main>
  );
}
