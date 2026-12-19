import { useState } from 'react';
import { Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { actionLabel, dayBoundary, outcomeInfo } from './auth.js';
import { describeStaffError, formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

const PAGE = 100;
const GROUPS = [
  { value: '', label: 'Alle Aktionen' },
  { value: 'consent.*', label: 'Einwilligungen und PDFs' },
  { value: 'session.*', label: 'Sitzungen' },
  { value: 'tablet.*', label: 'Patienten-Tablet' },
  { value: 'auth.*', label: 'Anmeldungen' },
  { value: 'user.*', label: 'Benutzerverwaltung' },
  { value: 'form.*', label: 'Formulare' },
  { value: 'delivery.*', label: 'Zustellung' },
];

/** The audit log, newest first. Read only: there is no button to change or delete an entry, and the database refuses it too. */
export default function AdminAudit({ api }) {
  const [filter, setFilter] = useState({ actor: '', action: '', outcome: '', from: '', to: '' });
  const [applied, setApplied] = useState(filter);
  const [offset, setOffset] = useState(0);
  const { data, error, loading, reload } = useLoad(() => api.listAudit({
    actor: applied.actor, action: applied.action, outcome: applied.outcome,
    from: dayBoundary(applied.from), to: dayBoundary(applied.to, true), limit: PAGE, offset,
  }), [applied, offset]);

  const apply = (e) => { e.preventDefault(); setOffset(0); setApplied(filter); };
  const set = (k) => (e) => setFilter({ ...filter, [k]: e.target.value });
  const entries = data?.entries ?? [];
  const total = data?.total ?? 0;

  return (
    <main className="page staffpage" data-testid="audit-page">
      <PageTitle>Zugriffsprotokoll</PageTitle>
      <p className="muted">Jeder Zugriff und jede Änderung wird festgehalten. Einträge können nicht geändert oder gelöscht werden.</p>
      <form className="panel filters" onSubmit={apply}>
        <label className="field"><span>Benutzer</span><input value={filter.actor} onChange={set('actor')} autoComplete="off" data-testid="audit-actor" /></label>
        <label className="field"><span>Aktion</span>
          <select value={filter.action} onChange={set('action')} data-testid="audit-action">
            {GROUPS.map((g) => <option key={g.value} value={g.value}>{g.label}</option>)}
          </select>
        </label>
        <label className="field"><span>Ergebnis</span>
          <select value={filter.outcome} onChange={set('outcome')} data-testid="audit-outcome">
            <option value="">Alle</option><option value="SUCCESS">Erfolg</option><option value="DENIED">Abgelehnt</option><option value="FAILURE">Fehler</option>
          </select>
        </label>
        <label className="field"><span>Von</span><input type="date" value={filter.from} onChange={set('from')} data-testid="audit-from" /></label>
        <label className="field"><span>Bis</span><input type="date" value={filter.to} onChange={set('to')} data-testid="audit-to" /></label>
        <button type="submit" className="btn primary" data-testid="audit-apply">Filtern</button>
      </form>
      <ErrorPanel info={error ? describeStaffError(error) : null} onRetry={reload} />
      {loading && !data && <p role="status">Wird geladen …</p>}
      {data && (
        <>
          <p data-testid="audit-total">{total} Einträge{total > PAGE ? `, angezeigt ${offset + 1}–${offset + entries.length}` : ''}</p>
          <div className="tablewrap">
            <table className="list" data-testid="audit-table">
              <thead><tr><th>Zeit</th><th>Benutzer</th><th>Aktion</th><th>Objekt</th><th>Ergebnis</th><th>IP</th><th>Hinweis</th></tr></thead>
              <tbody>
                {entries.map((e) => {
                  const o = outcomeInfo(e.outcome);
                  return (
                    <tr key={e.id} data-testid="audit-row">
                      <td>{formatDateTime(e.at)}</td>
                      <td>{e.actor}</td>
                      <td title={e.action}>{actionLabel(e.action)}</td>
                      <td>{e.targetType ? `${e.targetType}${e.targetId ? ` ${e.targetId}` : ''}` : '—'}</td>
                      <td><Chip tone={o.tone}>{o.label}</Chip></td>
                      <td>{e.ip ?? '—'}</td>
                      <td>{e.detail ?? ''}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <div className="actions tight">
            <button type="button" className="btn" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))} data-testid="audit-prev">Neuere</button>
            <button type="button" className="btn" disabled={offset + PAGE >= total} onClick={() => setOffset(offset + PAGE)} data-testid="audit-next">Ältere</button>
            <button type="button" className="btn" onClick={() => reload()}>Aktualisieren</button>
          </div>
        </>
      )}
    </main>
  );
}
