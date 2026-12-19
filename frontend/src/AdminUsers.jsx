import { useState } from 'react';
import { useAuth } from './AuthGate.jsx';
import { AdminNav, Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { MIN_PASSWORD, ROLES, ROLE_LABEL, passwordProblem } from './auth.js';
import { describeStaffError, formatDateTime } from './staff.js';
import { useLoad } from './useLoad.js';

const EMPTY = { username: '', displayName: '', roles: [], password: '' };

function RoleBoxes({ value, onChange, idPrefix }) {
  const toggle = (r) => onChange(value.includes(r) ? value.filter((x) => x !== r) : [...value, r]);
  return (
    <fieldset className="roles">
      <legend>Rollen</legend>
      {ROLES.map((r) => (
        <label key={r} className="check">
          <input type="checkbox" checked={value.includes(r)} onChange={() => toggle(r)} data-testid={`${idPrefix}-${r}`} /> {ROLE_LABEL[r]}
        </label>
      ))}
    </fieldset>
  );
}

/** Users: create, change roles, disable, reset the password, unlock. Only for the role ADMIN. */
export default function AdminUsers({ api }) {
  const me = useAuth()?.user;
  const { data: users, error, loading, reload } = useLoad(() => api.listUsers(), []);
  const [form, setForm] = useState(EMPTY);
  const [formError, setFormError] = useState('');
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState(null); // {id, displayName, roles, enabled}
  const [reset, setReset] = useState(null);     // {id, username, password}
  const [actionError, setActionError] = useState('');

  const run = async (fn, onFail) => {
    setBusy(true);
    try { await fn(); await reload(true); return true; }
    catch (e) { (onFail ?? setActionError)(e?.detail || describeStaffError(e).text); return false; }
    finally { setBusy(false); }
  };

  const create = async (e) => {
    e.preventDefault();
    setFormError('');
    const problem = passwordProblem(form.password, undefined, form.username);
    if (problem) return setFormError(problem);
    if (!form.roles.length) return setFormError('Mindestens eine Rolle wählen.');
    const ok = await run(() => api.createUser({ username: form.username.trim(), displayName: form.displayName.trim(), roles: form.roles, password: form.password, mustChangePassword: true }), setFormError);
    if (ok) setForm(EMPTY);
  };

  const save = async () => {
    setActionError('');
    if (!editing.roles.length) return setActionError('Mindestens eine Rolle wählen.');
    const ok = await run(() => api.updateUser(editing.id, { displayName: editing.displayName.trim(), roles: editing.roles, enabled: editing.enabled }));
    if (ok) setEditing(null);
  };

  const doReset = async () => {
    setActionError('');
    const problem = passwordProblem(reset.password, undefined, reset.username);
    if (problem) return setActionError(problem);
    const ok = await run(() => api.resetUserPassword(reset.id, reset.password));
    if (ok) setReset(null);
  };

  return (
    <main className="page staffpage" data-testid="admin-users">
      <PageTitle>Benutzer</PageTitle>
      <AdminNav current="users" />
      <ErrorPanel info={error ? describeStaffError(error) : null} onRetry={reload} />
      {actionError && <p className="warn" role="alert" data-testid="users-error">{actionError}</p>}

      <div className="tablewrap">
        <table className="list" data-testid="users-table">
          <thead><tr><th>Benutzername</th><th>Name</th><th>Rollen</th><th>Status</th><th>Letzte Anmeldung</th><th /></tr></thead>
          <tbody>
            {(users ?? []).map((u) => (
              <tr key={u.id} data-testid={`user-row-${u.username}`}>
                <td>{u.username}{me && u.username === me.username && <span className="muted"> (Sie)</span>}</td>
                <td>{u.displayName}</td>
                <td>{u.roles.map((r) => ROLE_LABEL[r] ?? r).join(', ')}</td>
                <td>
                  {!u.enabled ? <Chip tone="bad">Deaktiviert</Chip> : u.locked ? <Chip tone="bad">Gesperrt</Chip> : <Chip tone="ok">Aktiv</Chip>}
                  {u.mustChangePassword && <> <Chip tone="wait">Neues Passwort nötig</Chip></>}
                </td>
                <td>{formatDateTime(u.lastLoginAt)}</td>
                <td className="rowactions">
                  <button type="button" className="btn small" disabled={busy} onClick={() => { setEditing({ id: u.id, username: u.username, displayName: u.displayName, roles: u.roles, enabled: u.enabled }); setReset(null); }} data-testid={`edit-${u.username}`}>Bearbeiten</button>
                  <button type="button" className="btn small" disabled={busy} onClick={() => { setReset({ id: u.id, username: u.username, password: '' }); setEditing(null); }} data-testid={`reset-${u.username}`}>Passwort</button>
                  {u.locked && <button type="button" className="btn small" disabled={busy} onClick={() => run(() => api.unlockUser(u.id))} data-testid={`unlock-${u.username}`}>Entsperren</button>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {loading && !users && <p role="status">Wird geladen …</p>}
      </div>

      {editing && (
        <div className="panel" data-testid="edit-panel">
          <h2>{editing.username} bearbeiten</h2>
          <label className="field"><span>Anzeigename</span>
            <input value={editing.displayName} onChange={(e) => setEditing({ ...editing, displayName: e.target.value })} data-testid="edit-displayname" />
          </label>
          <RoleBoxes value={editing.roles} onChange={(roles) => setEditing({ ...editing, roles })} idPrefix="edit-role" />
          <label className="check"><input type="checkbox" checked={editing.enabled} onChange={(e) => setEditing({ ...editing, enabled: e.target.checked })} data-testid="edit-enabled" /> Konto ist aktiv</label>
          <p className="muted">Bei geänderten Rollen oder Deaktivierung wird die Person sofort abgemeldet.</p>
          <div className="actions tight">
            <button type="button" className="btn primary" disabled={busy || !editing.displayName.trim()} onClick={save} data-testid="edit-save">Speichern</button>
            <button type="button" className="btn" onClick={() => setEditing(null)}>Abbrechen</button>
          </div>
        </div>
      )}

      {reset && (
        <div className="panel" data-testid="reset-panel">
          <h2>Neues Startpasswort für {reset.username}</h2>
          <p className="muted">Die Person muss es bei der nächsten Anmeldung ändern und wird überall abgemeldet.</p>
          <label className="field"><span>Startpasswort (mindestens {MIN_PASSWORD} Zeichen)</span>
            <input type="text" value={reset.password} onChange={(e) => setReset({ ...reset, password: e.target.value })} autoComplete="off" data-testid="reset-password" />
          </label>
          <div className="actions tight">
            <button type="button" className="btn primary" disabled={busy || !reset.password} onClick={doReset} data-testid="reset-save">Passwort setzen</button>
            <button type="button" className="btn" onClick={() => setReset(null)}>Abbrechen</button>
          </div>
        </div>
      )}

      <form className="panel" onSubmit={create} data-testid="create-user">
        <h2>Neuer Benutzer</h2>
        <label className="field"><span>Benutzername (3–64 Zeichen, Buchstaben, Ziffern, . _ @ -)</span>
          <input value={form.username} onChange={(e) => setForm({ ...form, username: e.target.value })} autoComplete="off" data-testid="new-username" />
        </label>
        <label className="field"><span>Anzeigename (erscheint bei der Gegenzeichnung)</span>
          <input value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} autoComplete="off" data-testid="new-displayname" />
        </label>
        <RoleBoxes value={form.roles} onChange={(roles) => setForm({ ...form, roles })} idPrefix="new-role" />
        <label className="field"><span>Startpasswort (mindestens {MIN_PASSWORD} Zeichen, muss beim ersten Login geändert werden)</span>
          <input type="text" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} autoComplete="off" data-testid="new-password" />
        </label>
        {formError && <p className="warn" role="alert" data-testid="create-error">{formError}</p>}
        <button type="submit" className="btn primary" disabled={busy || !form.username.trim() || !form.displayName.trim()} data-testid="create-submit">Benutzer anlegen</button>
      </form>
    </main>
  );
}
