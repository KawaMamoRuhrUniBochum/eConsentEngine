import { useState } from 'react';
import { AdminNav, ErrorPanel, PageTitle } from './Common.jsx';
import { describeAdminError, downloadText, MAX_YEARS, parseRulesFile } from './admin.js';
import { formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

const EMPTY = { code: '', display: '', years: '30', inclusive: true };

/** The defaults for the validity of each policy. New drafts are pre-filled from here; existing versions never change. */
export default function AdminCatalog({ api }) {
  const { data, error, loading, reload } = useLoad(() => api.listCatalog(), []);
  const [form, setForm] = useState(EMPTY);
  const [failure, setFailure] = useState(null);
  const [note, setNote] = useState('');
  const [replace, setReplace] = useState(false);
  const [filter, setFilter] = useState('');

  const run = async (fn, message) => {
    setFailure(null);
    setNote('');
    try { await fn(); setNote(message); await reload(true); return true; } catch (err) { setFailure(describeAdminError(err)); return false; }
  };

  const save = async (e) => {
    e.preventDefault();
    const years = Number(form.years);
    if (!form.code.trim()) return setFailure({ text: 'Bitte einen Policy-Code eingeben.' });
    if (!Number.isInteger(years) || years < 1 || years > MAX_YEARS) return setFailure({ text: `Die Dauer muss eine ganze Zahl zwischen 1 und ${MAX_YEARS} sein.` });
    const ok = await run(() => api.putCatalog({ code: form.code.trim(), display: form.display.trim() || null, durationYears: years, inclusiveEndDay: form.inclusive }),
      'Gespeichert. Bestehende Formularversionen und Einwilligungen bleiben unverändert.');
    if (ok) setForm(EMPTY);
  };

  const remove = (c) => {
    if (!window.confirm(`Eintrag ${c.code} aus dem Katalog löschen?`)) return;
    run(() => api.deleteCatalog(c.code), 'Gelöscht.');
  };

  const exportRules = async () => {
    setFailure(null);
    try { downloadText('policy-validity-rules.json', JSON.stringify(await api.exportCatalog(), null, 2)); } catch (err) { setFailure(describeAdminError(err)); }
  };

  const importFile = async (e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setFailure(null);
    let rules;
    try { rules = parseRulesFile(await file.text()); } catch (err) { return setFailure({ text: err.message }); }
    await run(() => api.importCatalog(rules, replace), `${rules.length} Regeln importiert.`);
  };

  const shown = (data ?? []).filter((c) => !filter.trim() || `${c.code} ${c.display ?? ''}`.toLowerCase().includes(filter.trim().toLowerCase()));

  return (
    <main className="page wide staffpage">
      <PageTitle>Gültigkeiten der Policies</PageTitle>
      <AdminNav current="validity" />
      <p className="muted">Der Katalog enthält die Standard-Gültigkeitsdauer je Policy. Beim Hochladen einer Vorlage werden die Werte daraus übernommen;
        Policies, die hier fehlen, müssen Sie im Entwurf ergänzen. Eine Änderung hier gilt nur für <strong>neue</strong> Entwürfe.</p>

      <form className="panel" onSubmit={save} aria-label="Eintrag hinzufügen oder ändern">
        <h2>Eintrag hinzufügen oder ändern</h2>
        <div className="formrow">
          <label className="field"><span>Policy-Code (OID)</span>
            <input type="text" value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value })} data-testid="cat-code" placeholder="2.16.840.1.113883.3.1937.777.24.5.3.N" /></label>
          <label className="field"><span>Bezeichnung</span>
            <input type="text" value={form.display} onChange={(e) => setForm({ ...form, display: e.target.value })} data-testid="cat-display" /></label>
          <label className="field"><span>Gültig (Jahre)</span>
            <input type="text" inputMode="numeric" className="years" value={form.years} onChange={(e) => setForm({ ...form, years: e.target.value })} data-testid="cat-years" /></label>
          <label className="check"><input type="checkbox" checked={form.inclusive} onChange={(e) => setForm({ ...form, inclusive: e.target.checked })} data-testid="cat-inclusive" /> Endtag eingeschlossen</label>
        </div>
        <button type="submit" className="btn primary" data-testid="cat-save">Speichern</button>
      </form>

      <div className="toolbar no-print">
        <input type="search" className="search" placeholder="Suche: Code oder Bezeichnung" value={filter} onChange={(e) => setFilter(e.target.value)} aria-label="Suche" data-testid="cat-search" />
        <button type="button" className="btn small" onClick={exportRules} data-testid="cat-export">Exportieren (JSON)</button>
        <label className="btn small">Importieren …
          <input type="file" accept=".json,application/json" className="sr-only" onChange={importFile} data-testid="cat-import" /></label>
        <label className="check"><input type="checkbox" checked={replace} onChange={(e) => setReplace(e.target.checked)} data-testid="cat-replace" /> Katalog beim Import ersetzen</label>
      </div>

      <ErrorPanel info={failure} />
      {note && <p className="panel ok" role="status" data-testid="admin-note">{note}</p>}
      {error && <ErrorPanel info={describeAdminError(error)} onRetry={() => reload()} />}
      {loading && !data && <p role="status">Wird geladen …</p>}
      {data && shown.length === 0 && <p className="panel" data-testid="empty">Keine Einträge.</p>}
      {shown.length > 0 && (
        <div className="tablewrap">
          <table className="list" data-testid="catalog-table">
            <thead><tr><th>Policy</th><th>Gültig (Jahre)</th><th>Endtag eingeschlossen</th><th>Geändert</th><th><span className="sr-only">Aktionen</span></th></tr></thead>
            <tbody>
              {shown.map((c) => (
                <tr key={c.code} data-testid="catalog-row" data-code={c.code}>
                  <td><strong>{c.display || c.code}</strong><br /><code className="muted">{c.code}</code></td>
                  <td>{c.durationYears}</td>
                  <td>{c.inclusiveEndDay ? 'Ja' : 'Nein'}</td>
                  <td className="muted">{formatDateTime(c.updatedAt)}</td>
                  <td className="rowactions">
                    <button type="button" className="btn small" onClick={() => setForm({ code: c.code, display: c.display ?? '', years: String(c.durationYears), inclusive: c.inclusiveEndDay })}>Ändern</button>
                    <button type="button" className="btn small danger" onClick={() => remove(c)}>Löschen</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </main>
  );
}
