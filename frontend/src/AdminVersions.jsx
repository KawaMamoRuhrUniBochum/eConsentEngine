import { useState } from 'react';
import { AdminNav, Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { describeAdminError, versionStatusInfo, readAgeRange, SIGNER_ROLES } from './admin.js';
import { formatDateTime, hashShort } from './staff.js';
import { useLoad } from './useLoad.js';

/** Upload of template and profile (as a draft) and the list of all form versions. */
export default function AdminVersions({ api }) {
  const { data, error, loading, reload } = useLoad(() => api.adminListVersions(), [], 30000);
  const [template, setTemplate] = useState(null);
  const [profile, setProfile] = useState(null);
  const [templateKey, setTemplateKey] = useState('');
  const [minAge, setMinAge] = useState('');
  const [maxAge, setMaxAge] = useState('');
  const [signerRole, setSignerRole] = useState('PATIENT');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState(null);
  const [note, setNote] = useState('');

  const upload = async (e) => {
    e.preventDefault();
    setBusy(true);
    setFailure(null);
    const age = readAgeRange(minAge, maxAge);
    if (age.problem) { setFailure({ text: age.problem }); setBusy(false); return; }
    try {
      const r = await api.adminCreateDraft(template, profile, templateKey.trim() || undefined, { minAgeYears: age.min, maxAgeYears: age.max }, signerRole);
      location.hash = `#/admin/versions/${encodeURIComponent(r.version.id)}`;
    } catch (err) {
      setFailure(describeAdminError(err));
    } finally {
      setBusy(false);
    }
  };

  const act = async (fn, message) => {
    setFailure(null);
    try { await fn(); setNote(message); await reload(true); } catch (err) { setFailure(describeAdminError(err)); }
  };

  return (
    <main className="page wide staffpage">
      <PageTitle>Administration</PageTitle>
      <AdminNav current="forms" />

      <section className="panel" aria-labelledby="up-h">
        <h2 id="up-h">Neues Formular hochladen</h2>
        <p className="muted">Laden Sie die Vorlage (gICS-Austauschformat) und das Profil (MII Consent StructureDefinition) hoch.
          Das System legt einen <strong>Entwurf</strong> an und zeigt alle Policies der Vorlage. Policies ohne Gültigkeitsdauer
          müssen Sie ergänzen, bevor das Formular aktiviert werden kann.</p>
        <form onSubmit={upload}>
          <label className="field"><span>Vorlage (JSON)</span>
            <input type="file" accept=".json,application/json" required onChange={(e) => setTemplate(e.target.files?.[0] ?? null)} data-testid="up-template" /></label>
          <label className="field"><span>Profil (JSON)</span>
            <input type="file" accept=".json,application/json" required onChange={(e) => setProfile(e.target.files?.[0] ?? null)} data-testid="up-profile" /></label>
          <label className="field"><span>Vorlagenschlüssel (nur nötig, wenn die Datei mehrere Vorlagen enthält)</span>
            <input type="text" value={templateKey} placeholder="Domäne;Name;Version" onChange={(e) => setTemplateKey(e.target.value)} data-testid="up-key" /></label>
          <fieldset className="field" data-testid="up-age">
            <legend>Für welches Alter ist das Formular gedacht? (optional, in ganzen Jahren)</legend>
            <label>ab <input type="text" inputMode="numeric" size="4" value={minAge} onChange={(e) => setMinAge(e.target.value)} placeholder="z. B. 7" data-testid="up-min-age" /></label>
            {' '}
            <label>bis <input type="text" inputMode="numeric" size="4" value={maxAge} onChange={(e) => setMaxAge(e.target.value)} placeholder="z. B. 11" data-testid="up-max-age" /></label>
            <p className="muted">Leer lassen heißt: keine Grenze (Erwachsene: ab 18, kein „bis“). Das Personal sieht den Bereich bei der Formularwahl und
              wird gewarnt, wenn das Alter nicht passt; gesperrt wird nichts.</p>
          </fieldset>
          <fieldset className="field" data-testid="up-signer">
            <legend>Wer unterschreibt dieses Formular?</legend>
            {SIGNER_ROLES.map((r) => (
              <label key={r.value} className="choice">
                <input type="radio" name="signerRole" value={r.value} checked={signerRole === r.value} onChange={() => setSignerRole(r.value)} data-testid={`up-signer-${r.value}`} /> {r.label}
              </label>
            ))}
            <p className="muted">Die Vorlage selbst sagt das nicht (in gICS steht es in der Domäne). Bei „Sorgeberechtigte“ fragt das Personal beim Start, ob eine oder beide
              sorgeberechtigte Personen unterschreiben; das Tablet verlangt dann diese Unterschriften.</p>
          </fieldset>
          <button type="submit" className="btn primary" disabled={busy || !template || !profile} data-testid="up-submit">
            {busy ? 'Wird hochgeladen …' : 'Als Entwurf hochladen'}
          </button>
        </form>
      </section>

      <ErrorPanel info={failure} />
      {note && <p className="panel ok" role="status" data-testid="admin-note">{note}</p>}
      {error && <ErrorPanel info={describeAdminError(error)} onRetry={() => reload()} />}
      {loading && !data && <p role="status">Wird geladen …</p>}

      <h2>Formularversionen</h2>
      {data && data.length === 0 && <p className="panel" data-testid="empty">Noch keine Formularversion.</p>}
      {data && data.length > 0 && (
        <div className="tablewrap">
          <table className="list" data-testid="version-table">
            <thead><tr><th>Vorlage</th><th>Status</th><th>Policies</th><th>Angelegt</th><th>Dateien (SHA-256)</th><th><span className="sr-only">Aktionen</span></th></tr></thead>
            <tbody>
              {data.map((v) => {
                const s = versionStatusInfo(v.status);
                return (
                  <tr key={v.id} data-testid="version-row" data-status={v.status}>
                    <td><a href={`#/admin/versions/${encodeURIComponent(v.id)}`}><strong>{v.templateKey}</strong></a><br />
                      <span className="muted">{v.id.slice(0, 8)}{v.createdFrom ? ` · Kopie von ${v.createdFrom.slice(0, 8)}` : ''}</span></td>
                    <td><Chip tone={s.tone}>{s.label}</Chip></td>
                    <td>{v.legacyRules ? <span className="muted">Standardregeln (ältere Version)</span>
                      : v.missingCount > 0 ? <Chip tone="bad">{v.missingCount} ohne Gültigkeit</Chip> : `${v.policies.length}`}</td>
                    <td>{formatDateTime(v.createdAt)}</td>
                    <td className="muted"><code>V {hashShort(v.templateSha256)}</code><br /><code>P {hashShort(v.profileSha256)}</code></td>
                    <td className="rowactions">
                      {v.status === 'DRAFT' && <a className="btn small primary" href={`#/admin/versions/${encodeURIComponent(v.id)}`}>Bearbeiten</a>}
                      {v.status === 'ACTIVE' && <button type="button" className="btn small" onClick={() => act(() => api.adminRetire(v.id), 'Die Version ist außer Betrieb.')}>Außer Betrieb nehmen</button>}
                      {v.status === 'RETIRED' && <button type="button" className="btn small" onClick={() => act(() => api.adminReactivate(v.id), 'Die Version ist wieder aktiv.')}>Wieder aktivieren</button>}
                      {v.status !== 'DRAFT' && <a className="btn small" href={`#/admin/versions/${encodeURIComponent(v.id)}`}>Ansehen</a>}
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
