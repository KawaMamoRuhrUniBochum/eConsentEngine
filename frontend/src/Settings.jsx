import { useState } from 'react';
import { PageTitle } from './Common.jsx';
import { FUNCTIONS, MAX_FUNCTION, MAX_NAME, OTHER, functionChoice } from './staff.js';
import { staffProfile } from './storage.js';

/** Who works on this device. Name and function are offered again on the countersignature page. */
export default function Settings({ apiBase }) {
  const p = staffProfile.load();
  const [name, setName] = useState(p.name);
  const [choice, setChoice] = useState(functionChoice(p.function));
  const [other, setOther] = useState(functionChoice(p.function) === OTHER ? p.function : '');
  const [saved, setSaved] = useState(false);
  const fn = choice === OTHER ? other : choice;

  const save = (e) => {
    e.preventDefault();
    staffProfile.save({ name: name.trim(), function: fn.trim() });
    setSaved(true);
  };
  const touch = (set) => (e) => { set(e.target.value); setSaved(false); };

  return (
    <main className="page staffpage">
      <PageTitle>Einstellungen</PageTitle>
      <form className="panel" onSubmit={save}>
        <h2>Aufklärende Person auf diesem Gerät</h2>
        <p className="muted">Wird bei der Gegenzeichnung vorausgefüllt. Gespeichert wird nur in diesem Browser.</p>
        <label className="field"><span>Name</span><input value={name} onChange={touch(setName)} maxLength={MAX_NAME} autoComplete="off" data-testid="set-name" /></label>
        <label className="field">
          <span>Funktion</span>
          <select value={choice} onChange={touch(setChoice)} data-testid="set-function">
            <option value="">Keine Vorgabe</option>
            {FUNCTIONS.map((f) => <option key={f} value={f}>{f}</option>)}
            <option value={OTHER}>Andere …</option>
          </select>
        </label>
        {choice === OTHER && <label className="field"><span>Funktion (Freitext)</span><input value={other} onChange={touch(setOther)} maxLength={MAX_FUNCTION} autoComplete="off" /></label>}
        <button type="submit" className="btn primary" data-testid="set-save">Speichern</button>
        {saved && <p role="status" className="ok-text" data-testid="set-saved">Gespeichert.</p>}
      </form>
      <p className="muted">Server: <code>{apiBase}</code></p>
    </main>
  );
}
