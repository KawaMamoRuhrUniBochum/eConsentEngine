import { useState } from 'react';
import { Chip, ErrorPanel, PageTitle } from './Common.jsx';
import { describeStaffError, formatDateTime } from './staff.js';

/** Checks a PDF file: is it exactly a PDF this system created? */
export default function VerifyPdf({ api }) {
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const [name, setName] = useState('');
  const [failure, setFailure] = useState(null);

  const check = async (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setBusy(true);
    setResult(null);
    setFailure(null);
    setName(file.name);
    try {
      setResult(await api.verifyPdf(file));
    } catch (err) {
      setFailure(describeStaffError(err));
    } finally {
      setBusy(false);
      e.target.value = '';
    }
  };

  return (
    <main className="page staffpage">
      <PageTitle>PDF prüfen</PageTitle>
      <p className="muted">Wählen Sie eine PDF-Datei. Das System berechnet ihren Hash (SHA-256) und vergleicht ihn mit den Dokumenten, die es selbst erstellt hat.
        Schon die Änderung eines einzigen Zeichens macht aus einem Original eine unbekannte Datei.</p>
      <div className="panel">
        <label className="field">
          <span>PDF-Datei</span>
          <input type="file" accept="application/pdf,.pdf" onChange={check} disabled={busy} data-testid="verify-file" />
        </label>
        {busy && <p role="status">Wird geprüft …</p>}
      </div>
      <ErrorPanel info={failure} />
      {result && (
        <div className={`panel ${result.known ? 'ok' : 'error'}`} role="status" data-testid="verify-result" data-known={String(result.known)}>
          {result.known ? (
            <>
              <h2>Original</h2>
              <p>Diese Datei ist unverändert das Dokument, das am {formatDateTime(result.createdAt)} für die Einwilligung
                {' '}<a href={`#/consents/${encodeURIComponent(result.consentId)}`}>{result.consentId.slice(0, 8)}</a> erstellt wurde.</p>
              <p>{result.sealed ? <Chip tone="ok">Mit elektronischem Siegel</Chip> : <Chip tone="wait">Ohne elektronisches Siegel</Chip>}</p>
            </>
          ) : (
            <>
              <h2>Nicht als Original erkannt</h2>
              <p>Diese Datei ({name}) stimmt mit keinem vom System erstellten Dokument überein. Sie wurde verändert oder stammt nicht von diesem System.</p>
            </>
          )}
          <p className="muted">SHA-256: <code className="link" data-testid="verify-hash">{result.sha256}</code></p>
        </div>
      )}
    </main>
  );
}
