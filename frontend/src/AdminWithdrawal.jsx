import { useState } from 'react';
import { AdminNav, ErrorPanel, PageTitle } from './Common.jsx';
import { describeAdminError, parseTemplateFile, WITHDRAWAL_SLOTS } from './admin.js';
import { formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

/** The gICS withdrawal templates the engine uses when it delivers a Widerruf to gICS. */
export default function AdminWithdrawal({ api }) {
  const { data, error, loading, reload } = useLoad(() => api.listWithdrawalTemplates(), []);
  const [failure, setFailure] = useState(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(null);

  const run = async (slot, fn, message) => {
    setFailure(null);
    setNote('');
    setBusy(slot);
    try { await fn(); setNote(message); await reload(true); } catch (err) { setFailure(describeAdminError(err)); } finally { setBusy(null); }
  };

  const upload = async (slot, e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setFailure(null);
    setNote('');
    let parsed;
    try { parsed = parseTemplateFile(await file.text()); } catch (err) { return setFailure({ text: err.message }); }
    await run(slot, () => api.putWithdrawalTemplate(slot, parsed), 'Gespeichert. Der nächste Widerruf verwendet diese Vorlage.');
  };

  const remove = (slot, title) => {
    if (!window.confirm(`Die Vorlage „${title}“ löschen? Ein Widerruf kann danach nicht mehr an gICS gesendet werden, bis eine neue hochgeladen ist.`)) return;
    run(slot, () => api.deleteWithdrawalTemplate(slot), 'Gelöscht.');
  };

  const info = (slot) => (data ?? []).find((x) => x.slot === slot);

  return (
    <main className="page wide staffpage">
      <PageTitle>gICS-Widerrufsvorlagen</PageTitle>
      <AdminNav current="withdrawal" />
      <p className="muted">Wenn die Zustellung an gICS eingestellt ist, wird ein Widerruf dort als Widerruf (Vorlagentyp REVOCATION) gespeichert, nicht als zweite Einwilligung.
        Dafür braucht die Anwendung die Vorlagen als Austauschformat-Datei. Dieselben Vorlagen müssen bereits in gICS importiert sein (gleiche Domäne, gleicher Name, gleiche Version).</p>
      <ErrorPanel info={failure} />
      {note && <p className="panel ok" role="status" data-testid="admin-note">{note}</p>}
      {error && <ErrorPanel info={describeAdminError(error)} onRetry={() => reload()} />}
      {loading && !data && <p role="status">Wird geladen …</p>}
      {data && WITHDRAWAL_SLOTS.map(({ slot, title, help }) => {
        const t = info(slot);
        return (
          <section className="panel" key={slot} data-testid={`wt-${slot}`}>
            <h2>{title}</h2>
            <p className="muted">{help}</p>
            {t?.uploaded ? (
              <>
                <p data-testid={`wt-${slot}-key`}><strong>{t.templateKey}</strong></p>
                <p className="muted">{t.moduleCount} Module, davon {t.withdrawalModuleCount} mit Policies · hochgeladen {formatDateTime(t.uploadedAt)} · Prüfsumme <code>{t.sha256?.slice(0, 12)}</code></p>
                {t.uncovered?.length > 0 && (
                  <div className="panel error" role="alert" data-testid={`wt-${slot}-uncovered`}>
                    <p><strong>Nicht abgedeckt:</strong> Diese Policies aktiver Formulare kommen in keinem Modul der Vorlage vor. Ein Widerruf dafür könnte nicht an gICS gesendet werden.</p>
                    <ul>
                      {t.uncovered.map((u) => (
                        <li key={u.formVersionId}>{u.templateKey} ({u.formVersionId}): {u.policies.join(', ')}</li>
                      ))}
                    </ul>
                  </div>
                )}
                {slot === 'PARTIAL' && t.uncovered?.length === 0 && <p className="ok-text" data-testid={`wt-${slot}-covered`}>Alle Policies der aktiven Formulare sind abgedeckt.</p>}
              </>
            ) : (
              <p data-testid={`wt-${slot}-none`}>Noch keine Vorlage hochgeladen.</p>
            )}
            <div className="toolbar">
              <label className="btn small">{t?.uploaded ? 'Ersetzen …' : 'Hochladen …'}
                <input type="file" accept=".json,application/json" className="sr-only" disabled={busy === slot} onChange={(e) => upload(slot, e)} data-testid={`wt-${slot}-file`} /></label>
              {t?.uploaded && <button type="button" className="btn small danger" disabled={busy === slot} onClick={() => remove(slot, title)} data-testid={`wt-${slot}-delete`}>Löschen</button>}
            </div>
          </section>
        );
      })}
    </main>
  );
}
