import { useState } from 'react';
import { useCan } from './AuthGate.jsx';
import { Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { describeStaffError, formatDateTime, sessionStateInfo } from './staff.js';
import { useLoad } from './useLoad.js';

const linkOf = (id) => `${location.origin}${location.pathname}#/s/${id}`;

/** Sessions that were started: open ones can be taken to a tablet again or cancelled. */
export default function SessionList({ api }) {
  const canCancel = useCan('STAFF');
  const { data, error, loading, reload } = useLoad(() => api.listSessions(), [], 30000);
  const [actionError, setActionError] = useState(null);
  const [copied, setCopied] = useState(null);
  const [onlyOpen, setOnlyOpen] = useState(true);

  const cancel = async (s) => {
    if (!window.confirm(`Sitzung für ${s.patientName || s.patientRef} abbrechen?`)) return;
    setActionError(null);
    try { await api.cancelSession(s.sessionId); reload(true); } catch (e) { setActionError(describeStaffError(e)); reload(true); }
  };
  const copy = async (s) => {
    try { await navigator.clipboard.writeText(linkOf(s.sessionId)); setCopied(s.sessionId); } catch { setCopied(null); }
  };

  const rows = (data ?? []).filter((s) => !onlyOpen || s.state === 'OPEN');
  return (
    <main className="page wide staffpage">
      <PageTitle>Offene Sitzungen</PageTitle>
      <p className="muted">Sitzungen, die gestartet, aber noch nicht abgegeben wurden. Bereits abgegebene Erklärungen finden Sie unter „Einwilligungen“.</p>
      <label className="check"><input type="checkbox" checked={onlyOpen} onChange={(e) => setOnlyOpen(e.target.checked)} data-testid="only-open" /> Nur offene anzeigen</label>
      {error && <ErrorPanel info={describeStaffError(error)} onRetry={() => reload()} />}
      <ErrorPanel info={actionError} />
      {loading && !data && <p role="status">Wird geladen …</p>}
      {data && rows.length === 0 && <p className="panel" data-testid="empty">Keine Sitzungen.</p>}
      {rows.length > 0 && (
        <div className="tablewrap">
          <table className="list" data-testid="session-table">
            <thead><tr><th>Patient</th><th>Formular</th><th>Gestartet</th><th>Gültig bis</th><th>Status</th><th><span className="sr-only">Aktionen</span></th></tr></thead>
            <tbody>
              {rows.map((s) => {
                const st = sessionStateInfo(s.state);
                return (
                  <tr key={s.sessionId} data-testid="session-row" data-state={s.state}>
                    <td><strong>{s.patientName || s.patientRef}</strong><br /><span className="muted">{s.patientRef}</span></td>
                    <td className="muted">{s.templateKey}</td>
                    <td>{formatDateTime(s.createdAt)}</td>
                    <td>{formatDateTime(s.expiresAt)}</td>
                    <td><Chip tone={st.tone}>{st.label}</Chip>{s.revokesConsentId && <> <Chip tone="bad" testid="session-revocation">Widerruf</Chip></>}</td>
                    <td className="rowactions">
                      {s.state === 'OPEN' && (
                        <>
                          <a className="btn small primary" href={`#/s/${encodeURIComponent(s.sessionId)}`} data-testid="open-session">Auf diesem Tablet öffnen</a>
                          <button type="button" className="btn small" onClick={() => copy(s)}>{copied === s.sessionId ? 'Kopiert' : 'Link kopieren'}</button>
                          {canCancel && <button type="button" className="btn small danger" onClick={() => cancel(s)} data-testid="cancel-session">Abbrechen</button>}
                        </>
                      )}
                      {s.state === 'SUBMITTED' && s.consentId && <a className="btn small" href={`#/consents/${encodeURIComponent(s.consentId)}`}>Einwilligung</a>}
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
