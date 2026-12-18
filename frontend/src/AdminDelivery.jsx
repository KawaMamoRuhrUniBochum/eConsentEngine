import { useState } from 'react';
import { AdminNav, Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { deliveryStatusInfo, describeAdminError, nextStep, targetLabel } from './admin.js';
import { formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

/** Where the complete consents go and what happened to each one. Refreshes every 10 seconds. */
export default function AdminDelivery({ api }) {
  const { data, error, loading, reload } = useLoad(() => api.getDelivery(), [], 10000);
  const [failure, setFailure] = useState(null);
  const [test, setTest] = useState(null);
  const [busy, setBusy] = useState(false);

  const retry = async (id) => {
    setFailure(null);
    try { await api.retryDelivery(id); await reload(true); } catch (e) { setFailure(describeAdminError(e)); }
  };

  const runTest = async () => {
    setBusy(true);
    setTest(null);
    setFailure(null);
    try { setTest(await api.testDelivery()); } catch (e) { setFailure(describeAdminError(e)); } finally { setBusy(false); }
  };

  return (
    <main className="page wide staffpage">
      <PageTitle>Zustellung</PageTitle>
      <AdminNav current="delivery" />
      <p className="muted">Vollständige Einwilligungen (beide Unterschriften, PDF erstellt) werden im Hintergrund an das eingestellte Ziel gesendet.
        Das Ziel und seine Zugangsdaten stehen in der Konfiguration (<code>econsent.delivery.*</code>), nicht hier.</p>

      {error && <ErrorPanel info={describeAdminError(error)} onRetry={() => reload()} />}
      {loading && !data && <p role="status">Wird geladen …</p>}
      <ErrorPanel info={failure} />

      {data && (
        <>
          <section className="panel" data-testid="delivery-target" data-enabled={String(data.enabled)}>
            <h2>Ziel: {targetLabel(data.target)}</h2>
            <p>{data.description}</p>
            {!data.enabled && (
              <p className="muted">Die Zustellung ist ausgeschaltet. Einwilligungen bleiben im System. Zum Einschalten
                <code> econsent.delivery.target</code> auf <code>fhir</code> oder <code>gics</code> setzen und das Backend neu starten.</p>
            )}
            {data.enabled && (
              <>
                <p data-testid="delivery-counts">
                  <Chip tone="wait">{data.pending} wartend</Chip>{' '}
                  <Chip tone="ok">{data.sent} zugestellt</Chip>{' '}
                  <Chip tone={data.failed > 0 ? 'bad' : 'none'}>{data.failed} fehlgeschlagen</Chip>
                </p>
                <button type="button" className="btn" onClick={runTest} disabled={busy} data-testid="delivery-test">Verbindung testen</button>
                {test && (
                  <p className={`panel ${test.ok ? 'ok' : 'error'}`} role="status" data-testid="delivery-test-result" data-ok={String(test.ok)}>
                    {test.ok ? '✓ ' : '✗ '}{test.message}
                  </p>
                )}
              </>
            )}
          </section>

          {data.enabled && data.records.length === 0 && <p className="panel" data-testid="empty">Noch keine vollständige Einwilligung zuzustellen.</p>}
          {data.records.length > 0 && (
            <div className="tablewrap">
              <table className="list" data-testid="delivery-table">
                <thead><tr><th>Patient</th><th>Formular</th><th>Status</th><th>Versuche</th><th>Letzter Versuch</th><th>Nächster Schritt</th><th><span className="sr-only">Aktionen</span></th></tr></thead>
                <tbody>
                  {data.records.map((r) => {
                    const s = deliveryStatusInfo(r.status);
                    return (
                      <tr key={r.consentId} data-testid="delivery-row" data-status={r.status}>
                        <td><a href={`#/consents/${encodeURIComponent(r.consentId)}`}><strong>{r.patientName || r.patientRef || '—'}</strong></a><br /><span className="muted">{r.patientRef}</span></td>
                        <td className="muted">{r.templateKey}</td>
                        <td><Chip tone={s.tone}>{s.label}</Chip></td>
                        <td>{r.attempts}</td>
                        <td>{formatDateTime(r.lastAttemptAt)}{r.lastError && <div className="fielderror" data-testid="delivery-error">{r.lastError}</div>}</td>
                        <td className="muted">{nextStep(r, data.maxAttempts)}</td>
                        <td className="rowactions">
                          {r.status === 'FAILED' && <button type="button" className="btn small primary" onClick={() => retry(r.consentId)} data-testid="delivery-retry">Erneut senden</button>}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </main>
  );
}
