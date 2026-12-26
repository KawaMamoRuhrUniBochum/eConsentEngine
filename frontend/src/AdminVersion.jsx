import { useEffect, useState } from 'react';
import { AdminNav, Chip, ErrorPanel, PageTitle } from './Common.jsx';
import Html from './Html.jsx';
import { buildValidityRequest, canActivate, groupPlaceholders, PLACEHOLDER_KINDS, placeholderReasonOk, readAgeRange, SIGNER_ROLES, describeAdminError, describeValidity, missingRows, rowProblem, sourceInfo, toEditRows, versionStatusInfo } from './admin.js';
import { formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

/** One form version. A draft has an editable validity table; activation is only possible when every policy has a period. */
export default function AdminVersion({ api, id }) {
  const { data: v, error, loading, reload } = useLoad(() => api.adminGetVersion(id), [id]);
  const [rows, setRows] = useState([]);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState(null);
  const [result, setResult] = useState(null);
  const [retireOthers, setRetireOthers] = useState(true);
  const [remember, setRemember] = useState(true);
  const [preview, setPreview] = useState(null);
  const [ageEdit, setAgeEdit] = useState(null); // {min, max} as typed, null: not edited
  const [ageSaved, setAgeSaved] = useState(false);
  const [roleSaved, setRoleSaved] = useState(false);
  const [reason, setReason] = useState('');

  useEffect(() => { if (v && !dirty) setRows(toEditRows(v.policies)); }, [v, dirty]);

  const edit = (code, patch) => { setDirty(true); setResult(null); setRows((rs) => rs.map((r) => (r.code === code ? { ...r, ...patch, touched: true } : r))); };
  const guard = async (fn) => {
    setBusy(true);
    setFailure(null);
    try { return await fn(); } catch (err) { setFailure(describeAdminError(err)); return undefined; } finally { setBusy(false); }
  };

  const save = () => guard(async () => {
    await api.adminSetValidity(id, buildValidityRequest(rows));
    setDirty(false);
    await reload(true);
  });

  const activate = () => guard(async () => {
    await api.adminSetValidity(id, buildValidityRequest(rows));
    setDirty(false);
    const r = await api.adminActivate(id, { retireOthers, rememberInCatalog: remember, placeholderReason: v.placeholders?.length ? reason.trim() : undefined });
    setResult(r);
    await reload(true);
  });

  const discard = async () => {
    if (!window.confirm('Diesen Entwurf wirklich löschen?')) return;
    const ok = await guard(async () => { await api.adminDeleteDraft(id); return true; });
    if (ok) location.hash = '#/admin';
  };

  const copy = async () => {
    const r = await guard(() => api.adminCopy(id));
    if (r) location.hash = `#/admin/versions/${encodeURIComponent(r.version.id)}`;
  };

  const saveAge = () => guard(async () => {
    const age = readAgeRange(ageEdit.min, ageEdit.max);
    if (age.problem) { setFailure({ text: age.problem }); return; }
    await api.adminSetAgeRange(id, age.min, age.max);
    setAgeEdit(null);
    setAgeSaved(true);
    await reload(true);
  });

  const saveRole = (role) => guard(async () => {
    await api.adminSetSignerRole(id, role);
    setRoleSaved(true);
    await reload(true);
  });

  const showPreview = () => guard(async () => setPreview(await api.adminPreview(id)));

  if (error) return <main className="page wide staffpage"><PageTitle>Formularversion</PageTitle><ErrorPanel info={describeAdminError(error)} onRetry={() => reload()} /></main>;
  if (loading && !v) return <main className="page wide staffpage"><p role="status">Wird geladen …</p></main>;
  if (!v) return null;

  const s = versionStatusInfo(v.status);
  const draft = v.status === 'DRAFT';
  const missing = missingRows(rows);

  return (
    <main className="page wide staffpage">
      <PageTitle>Formularversion</PageTitle>
      <AdminNav current="forms" />
      <p><a href="#/admin">← Alle Formulare</a></p>

      <div className="panel">
        <h2>{v.templateKey} <Chip tone={s.tone} testid="version-status">{s.label}</Chip></h2>
        <p className="muted">Nr. {v.id} · angelegt {formatDateTime(v.createdAt)}{v.activatedAt ? ` · aktiviert ${formatDateTime(v.activatedAt)}` : ''}
          {v.createdFrom ? ` · Kopie von ${v.createdFrom.slice(0, 8)}` : ''}</p>
        <p className="muted">SHA-256 Vorlage: <code>{v.templateSha256}</code><br />SHA-256 Profil: <code>{v.profileSha256}</code></p>
      </div>

      <section aria-labelledby="age-h" className="panel" data-testid="age-range">
        <h2 id="age-h">Alter</h2>
        <p className="muted">Für welches Alter ist dieses Formular gedacht? Das Personal sieht den Bereich bei der Formularwahl und wird gewarnt, wenn das Alter der
          Person nicht passt; gesperrt wird nichts. Leer heißt: keine Grenze. Die Angabe ist in jedem Zustand änderbar, sie ändert nichts an der Einwilligung selbst.</p>
        {(() => {
          const cur = ageEdit ?? { min: v.minAgeYears ?? '', max: v.maxAgeYears ?? '' };
          const edit = (k) => (e) => { setAgeSaved(false); setAgeEdit({ ...cur, [k]: e.target.value }); };
          return (
            <div className="actions tight">
              <label>ab <input type="text" inputMode="numeric" size="4" value={cur.min} onChange={edit('min')} data-testid="age-min" /></label>
              <label>bis <input type="text" inputMode="numeric" size="4" value={cur.max} onChange={edit('max')} data-testid="age-max" /></label>
              <button type="button" className="btn" disabled={busy || !ageEdit} onClick={saveAge} data-testid="age-save">Speichern</button>
              {ageSaved && <span role="status" data-testid="age-saved">Gespeichert.</span>}
            </div>
          );
        })()}
      </section>

      <section aria-labelledby="role-h" className="panel" data-testid="signer-role">
        <h2 id="role-h">Wer unterschreibt?</h2>
        <p className="muted">Bei „Sorgeberechtigte“ wählt das Personal beim Start, ob eine oder beide sorgeberechtigte Personen unterschreiben. Die Unterschriften gehen als
          Sorgeberechtigte in die PDF-Datei und nach gICS (parent_1, parent_2). Die Angabe ist in jedem Zustand änderbar und gilt für neue Sitzungen.</p>
        {SIGNER_ROLES.map((r) => (
          <label key={r.value} className="choice">
            <input type="radio" name="role" value={r.value} checked={(v.signerRole ?? 'PATIENT') === r.value} disabled={busy}
              onChange={() => { setRoleSaved(false); saveRole(r.value); }} data-testid={`role-${r.value}`} /> {r.label}
          </label>
        ))}
        {roleSaved && <span role="status" data-testid="role-saved">Gespeichert.</span>}
      </section>

      <section aria-labelledby="val-h">
        <h2 id="val-h">Gültigkeit der Policies</h2>
        {draft ? (
          <p className="muted">Jede Policy der Vorlage braucht eine Gültigkeitsdauer. Werte aus dem Katalog sind vorausgefüllt und können für dieses Formular
            geändert werden. Nach der Aktivierung sind die Werte dieser Version festgeschrieben; bereits erstellte Einwilligungen ändern sich nie.</p>
        ) : (
          <p className="muted">Diese Werte sind für diese Version festgeschrieben. Für andere Werte legen Sie mit „Neue Version daraus“ einen Entwurf an.</p>
        )}
        {v.legacyRules && <p className="panel" data-testid="legacy">Diese Version stammt aus der Zeit vor der Verwaltung der Gültigkeiten und verwendet die Standardregeln des Systems.</p>}

        {draft && missing.length > 0 && (
          <div className="panel error" role="alert" data-testid="missing-banner">
            <strong>{missing.length === 1 ? '1 Policy hat noch keine Gültigkeitsdauer.' : `${missing.length} Policies haben noch keine Gültigkeitsdauer.`}</strong>
            {' '}Bitte ergänzen, sonst kann das Formular nicht aktiviert werden.
          </div>
        )}

        {draft && rows.length > 0 && (
          <div className="tablewrap">
            <table className="list" data-testid="validity-table">
              <thead><tr><th>Policy</th><th>Verwendet in</th><th>Quelle</th><th>Gültig (Jahre)</th><th>Endtag eingeschlossen</th></tr></thead>
              <tbody>
                {rows.map((r) => {
                  const src = sourceInfo(r.touched ? (r.years === '' ? 'MISSING' : 'ENTERED') : r.source);
                  const problem = rowProblem(r);
                  const miss = r.years === '';
                  return (
                    <tr key={r.code} data-testid="policy-row" data-code={r.code} data-missing={String(miss || Boolean(problem))} className={miss || problem ? 'row-missing' : ''}>
                      <td><strong>{r.display || r.code}</strong><br /><code className="muted">{r.code}</code></td>
                      <td className="muted">{r.modules.join(', ') || '—'}</td>
                      <td><Chip tone={src.tone}>{src.label}</Chip></td>
                      <td>
                        <input type="text" inputMode="numeric" className="years" value={r.years} aria-label={`Gültigkeit in Jahren für ${r.display || r.code}`}
                          aria-invalid={miss || Boolean(problem)} onChange={(e) => edit(r.code, { years: e.target.value })} data-testid="years" />
                        {problem && <div className="fielderror" role="alert">{problem}</div>}
                      </td>
                      <td><input type="checkbox" checked={r.inclusive} aria-label={`Endtag eingeschlossen für ${r.display || r.code}`}
                        onChange={(e) => edit(r.code, { inclusive: e.target.checked })} data-testid="inclusive" /></td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
        {draft && rows.length === 0 && <p className="panel error" data-testid="no-policies">Die Vorlage enthält keine Policies mit FHIR-Policy-Code. Sie kann so nicht aktiviert werden.</p>}

        {!draft && v.policies.length > 0 && (
          <div className="tablewrap">
            <table className="list" data-testid="validity-readonly">
              <thead><tr><th>Policy</th><th>Verwendet in</th><th>Gültigkeit</th><th>Quelle</th></tr></thead>
              <tbody>
                {v.policies.map((p) => (
                  <tr key={p.code}>
                    <td><strong>{p.display || p.code}</strong><br /><code className="muted">{p.code}</code></td>
                    <td className="muted">{(p.modules ?? []).join(', ') || '—'}</td>
                    <td>{describeValidity(p)}</td>
                    <td><Chip tone={sourceInfo(p.source).tone}>{sourceInfo(p.source).label}</Chip></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <ErrorPanel info={failure} />
      {result && (
        <div className="panel ok" role="status" data-testid="activated">
          <h2>Das Formular ist aktiv</h2>
          <p>{result.questions} Fragen, geprüft mit: {result.dryRuns.join('; ')}.</p>
          {result.warnings?.length > 0 && <ul>{result.warnings.map((w) => <li key={w}>{w}</li>)}</ul>}
        </div>
      )}

      {draft && v.placeholders?.length > 0 && (
        <section className="panel error no-print" role="alert" aria-label="Offene Platzhalter" data-testid="placeholders">
          <h2>Der Text enthält noch {v.placeholders.length} offene Stellen</h2>
          <p>Die Vorlage enthält Platzhalter, die das Krankenhaus noch ausfüllen oder entscheiden muss (zum Beispiel Name der Einrichtung, Träger der Biobank,
            „falls zutreffend“). Ein Formular mit solchen Stellen darf nicht an Patientinnen und Patienten gehen. Empfohlen: den Text in gICS anpassen
            und eine neue Version hochladen. Nur wenn der Text bewusst so verwendet werden soll, kann er mit einer Begründung aktiviert werden.</p>
          {groupPlaceholders(v.placeholders).map((g) => (
            <div key={g.where}>
              <p><strong>{g.where}</strong></p>
              <ul>{g.items.map((f, i) => <li key={`${g.where}-${i}`}>{f.text} <span className="muted">({PLACEHOLDER_KINDS[f.kind] ?? f.kind})</span></li>)}</ul>
            </div>
          ))}
          <label>Begründung für die Aktivierung (mindestens 10 Zeichen, wird protokolliert)
            <textarea rows="3" value={reason} onChange={(e) => setReason(e.target.value)} data-testid="placeholder-reason" /></label>
        </section>
      )}
      {!draft && v.placeholderConfirmation && (
        <section className="panel" data-testid="placeholder-confirmation" aria-label="Aktiviert mit offenen Platzhaltern">
          <h2>Mit offenen Platzhaltern aktiviert</h2>
          <p>{v.placeholderConfirmation.count} offene Stelle(n) im Text. Begründung von {v.placeholderConfirmation.by} am {formatDateTime(v.placeholderConfirmation.at)}:</p>
          <blockquote>{v.placeholderConfirmation.reason}</blockquote>
        </section>
      )}

      {draft && (
        <section className="panel no-print" aria-label="Aktivieren">
          <label className="check"><input type="checkbox" checked={remember} onChange={(e) => setRemember(e.target.checked)} data-testid="remember" />
            {' '}Neu eingetragene Werte im Katalog merken (für künftige Vorlagen)</label>
          <label className="check"><input type="checkbox" checked={retireOthers} onChange={(e) => setRetireOthers(e.target.checked)} data-testid="retire-others" />
            {' '}Andere aktive Versionen dieser Vorlage außer Betrieb nehmen</label>
          <div className="rowactions left">
            <button type="button" className="btn" onClick={save} disabled={busy || !dirty} data-testid="save">Speichern</button>
            <button type="button" className="btn primary" onClick={activate} disabled={busy || !canActivate(rows) || rows.some((r) => rowProblem(r)) || (v.placeholders?.length > 0 && !placeholderReasonOk(reason))} data-testid="activate">
              Prüfen und aktivieren
            </button>
            <button type="button" className="btn" onClick={showPreview} disabled={busy} data-testid="preview">Vorschau des Formulars</button>
            <button type="button" className="btn danger" onClick={discard} disabled={busy} data-testid="discard">Entwurf löschen</button>
          </div>
          {v.placeholders?.length > 0 && !placeholderReasonOk(reason) && <p className="muted" data-testid="placeholder-hint">Aktivieren ist erst möglich, wenn eine Begründung für die offenen Stellen eingetragen ist.</p>}
          {!canActivate(rows) && rows.length > 0 && <p className="muted" data-testid="activate-hint">Aktivieren ist erst möglich, wenn jede Policy eine Gültigkeitsdauer hat.</p>}
        </section>
      )}
      {!draft && (
        <section className="rowactions left no-print">
          <button type="button" className="btn primary" onClick={copy} disabled={busy} data-testid="copy">Neue Version daraus (Gültigkeit ändern)</button>
          <button type="button" className="btn" onClick={showPreview} disabled={busy} data-testid="preview">Vorschau des Formulars</button>
        </section>
      )}

      {preview && (
        <section className="panel" data-testid="preview-panel" aria-label="Vorschau">
          <h2>Vorschau</h2>
          <Html html={preview.headerHtml} />
          <Html html={preview.titleHtml} />
          {preview.blocks.map((b) => (
            <div key={b.moduleKey} className="previewblock">
              <p className="muted">{b.type === 'QUESTION' ? `Frage${b.mandatory ? ' (erforderlich)' : ''}: ${b.moduleName}` : 'Information'}</p>
              <Html html={b.titleHtml} /><Html html={b.textHtml} />
            </div>
          ))}
        </section>
      )}
    </main>
  );
}
