import { useState } from 'react';
import { AdminNav, ErrorPanel, PageTitle } from './Common.jsx';
import { describeAdminError, groupPlaceholders, isPlaceholderRejection, parseTemplateFile, PLACEHOLDER_KINDS, placeholderLines, placeholderReasonOk, WITHDRAWAL_SLOTS } from './admin.js';
import { formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

/** The gICS withdrawal templates the engine uses when it delivers a Widerruf to gICS. */
export default function AdminWithdrawal({ api }) {
  const { data, error, loading, reload } = useLoad(() => api.listWithdrawalTemplates(), []);
  const [failure, setFailure] = useState(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(null);
  const [pending, setPending] = useState(null); // {slot, parsed, lines}: a file refused because of placeholders, waiting for a reason
  const [reason, setReason] = useState('');

  const run = async (slot, fn, message) => {
    setFailure(null);
    setNote('');
    setBusy(slot);
    try { await fn(); setNote(message); await reload(true); return true; } catch (err) { setFailure(describeAdminError(err)); return false; } finally { setBusy(null); }
  };

  const store = async (slot, parsed, why) => {
    setFailure(null);
    setNote('');
    setBusy(slot);
    try {
      await api.putWithdrawalTemplate(slot, parsed, why);
      setPending(null);
      setReason('');
      setNote('Gespeichert. Der nächste Widerruf verwendet diese Vorlage.');
      await reload(true);
    } catch (err) {
      if (!why && isPlaceholderRejection(err)) { setPending({ slot, parsed, lines: placeholderLines(err) }); setReason(''); } else setFailure(describeAdminError(err));
    } finally { setBusy(null); }
  };

  const upload = async (slot, e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setFailure(null);
    setNote('');
    let parsed;
    try { parsed = parseTemplateFile(await file.text()); } catch (err) { return setFailure({ text: err.message }); }
    setPending(null);
    await store(slot, parsed);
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
      {pending && (
        <section className="panel error" role="alert" data-testid="wt-placeholders">
          <h2>Die Datei für „{WITHDRAWAL_SLOTS.find((x) => x.slot === pending.slot)?.title}“ enthält offene Stellen</h2>
          <p>Der Text enthält Platzhalter, die das Krankenhaus noch ausfüllen muss (zum Beispiel die zuständige Stelle mit Adresse, Mail und Telefon).
            Empfohlen: die Vorlage in gICS anpassen, neu exportieren und hier hochladen. Nur wenn sie bewusst so verwendet werden soll, kann sie mit einer Begründung gespeichert werden.</p>
          <ul>{pending.lines.map((l, i) => <li key={i}>{l}</li>)}</ul>
          <label>Begründung (mindestens 10 Zeichen, wird protokolliert)
            <textarea rows="3" value={reason} onChange={(e) => setReason(e.target.value)} data-testid="wt-reason" /></label>
          <div className="toolbar">
            <button type="button" className="btn small primary" disabled={busy === pending.slot || !placeholderReasonOk(reason)} onClick={() => store(pending.slot, pending.parsed, reason.trim())} data-testid="wt-confirm">Trotzdem speichern</button>
            <button type="button" className="btn small" onClick={() => { setPending(null); setReason(''); }} data-testid="wt-cancel">Abbrechen</button>
          </div>
        </section>
      )}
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
                {t.placeholderConfirmation && (
                  <p className="muted" data-testid={`wt-${slot}-confirmation`}>Mit {t.placeholderConfirmation.count} offenen Stelle(n) gespeichert. Begründung von {t.placeholderConfirmation.by} am {formatDateTime(t.placeholderConfirmation.at)}: {t.placeholderConfirmation.reason}</p>
                )}
                {t.placeholders?.length > 0 && (
                  <details data-testid={`wt-${slot}-placeholders`}>
                    <summary>{t.placeholders.length} offene Stelle(n) im Text</summary>
                    {groupPlaceholders(t.placeholders).map((g) => (
                      <div key={g.where}><p><strong>{g.where}</strong></p>
                        <ul>{g.items.map((f, i) => <li key={`${g.where}-${i}`}>{f.text} <span className="muted">({PLACEHOLDER_KINDS[f.kind] ?? f.kind})</span></li>)}</ul></div>
                    ))}
                  </details>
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
