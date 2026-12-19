import { useState } from 'react';
import { useCan } from './AuthGate.jsx';
import Html from './Html.jsx';
import { Chip, ErrorPanel, PageTitle, SignatureImage } from './Common.jsx';
import { describeStaffError, formatDateTime, hashShort, workflowInfo } from './staff.js';
import { useLoad } from './useLoad.js';

/** The PDF of a complete consent: download, hash, seal. */
function PdfPanel({ api, id }) {
  const { data: info, error, reload } = useLoad(() => api.getPdfInfo(id), [id]);
  if (error) {
    return (
      <div className="panel error" data-testid="pdf-error">
        <p>Das PDF konnte nicht erstellt werden. Die Einwilligung und beide Unterschriften sind gespeichert.</p>
        <button type="button" className="btn" onClick={() => reload()}>Erneut versuchen</button>
      </div>
    );
  }
  if (!info) return <p role="status" className="muted">PDF wird erstellt …</p>;
  return (
    <div className="panel" data-testid="pdf-panel">
      <h2>PDF-Dokument</h2>
      <p>
        <a className="btn primary" href={api.pdfUrl(id)} download data-testid="pdf-download">PDF herunterladen</a>
      </p>
      <p>{info.sealed ? <Chip tone="ok">Mit elektronischem Siegel</Chip> : <Chip tone="wait">Ohne elektronisches Siegel</Chip>}
        {' '}<span className="muted">{info.sealDescription}</span></p>
      <p className="muted">Erstellt am {formatDateTime(info.createdAt)} · {Math.max(1, Math.round(info.size / 1024))} KB</p>
      <p className="muted">SHA-256: <code className="link" title={info.sha256} data-testid="pdf-hash">{hashShort(info.sha256)}</code>
        {' '}<button type="button" className="btn link" onClick={() => navigator.clipboard?.writeText(info.sha256)}>Hash kopieren</button></p>
    </div>
  );
}

function SignatureBox({ title, sig, who, children }) {
  return (
    <div className="sigbox">
      <h3>{title}</h3>
      {sig ? (
        <>
          <SignatureImage sig={sig} alt={`Unterschrift ${sig.signerName ?? ''}`} />
          <p className="sigmeta"><strong>{sig.signerName}</strong>{sig.function ? `, ${sig.function}` : ''}<br />
            <span>{formatDateTime(sig.signedAt)}</span></p>
        </>
      ) : <p className="muted pending" data-testid={`pending-${who}`}>Noch nicht unterschrieben</p>}
      {children}
    </div>
  );
}

/** One consent: signed text, both signatures, print copy, FHIR resource. */
export default function ConsentDetail({ api, id }) {
  const canCountersign = useCan('DOCTOR');
  const { data: doc, error, loading, reload } = useLoad(() => api.getDocument(id), [id]);
  const [fhir, setFhir] = useState(null);
  const [fhirError, setFhirError] = useState(null);

  const showFhir = async () => {
    if (fhir) { setFhir(null); return; }
    setFhirError(null);
    try { setFhir(JSON.stringify(await api.getFhir(id), null, 2)); } catch (e) { setFhirError(describeStaffError(e)); }
  };

  if (error) return <main className="page wide"><ErrorPanel info={describeStaffError(error)} onRetry={reload} /><a href="#/consents">Zur Liste</a></main>;
  if (loading || !doc) return <main className="page wide"><p role="status">Wird geladen …</p></main>;

  const c = doc.consent;
  const w = workflowInfo(c.workflowState);
  return (
    <main className="page wide staffpage">
      <div className="no-print">
        <p><a href="#/consents">← Alle Einwilligungen</a></p>
        <PageTitle>{c.patientName || c.patientRef}</PageTitle>
        <p className="muted">{c.patientRef} · {c.templateKey} · Nr. {c.id.slice(0, 8)}</p>
        <p><Chip tone={w.tone} testid="detail-state">{w.label}</Chip></p>
        {c.workflowState === 'NEEDS_ATTENTION' && (
          <div className="panel error" data-testid="attention">
            <p>Die Einwilligung wurde gespeichert, aber nicht fehlerfrei erstellt (Status {c.status}). Sie kann nicht gegenzeichnet werden.</p>
            {doc.messages?.length > 0 && <ul>{doc.messages.slice(0, 8).map((m) => <li key={m}>{m}</li>)}</ul>}
          </div>
        )}
        <div className="actions tight">
          {canCountersign && c.workflowState === 'AWAITING_COUNTERSIGNATURE' && (
            <a className="btn primary" href={`#/consents/${encodeURIComponent(c.id)}/countersign`} data-testid="to-countersign">Jetzt gegenzeichnen</a>
          )}
          <button type="button" className="btn" onClick={() => window.print()} data-testid="print">Kopie für die Patientin / den Patienten drucken</button>
          <button type="button" className="btn" onClick={showFhir} data-testid="toggle-fhir">{fhir ? 'FHIR ausblenden' : 'FHIR-Ressource anzeigen'}</button>
        </div>
        {c.workflowState === 'AWAITING_COUNTERSIGNATURE' && (
          <p className="muted">Eine Kopie sollte erst gedruckt werden, wenn beide Unterschriften vorliegen.</p>
        )}
        {c.workflowState === 'COMPLETE' && <PdfPanel api={api} id={c.id} />}
        <ErrorPanel info={fhirError} />
        {fhir && <pre className="fhir" data-testid="fhir">{fhir}</pre>}
      </div>

      <article className="printdoc" data-testid="printdoc">
        <header className="printhead">
          <h2>Einwilligungserklärung</h2>
          <p><strong>{c.patientName || '—'}</strong> · {c.patientRef}<br />
            {c.institutionName} · {c.templateKey}<br />
            Erklärung vom {formatDateTime(c.signedAt)} · Nr. {c.id}</p>
        </header>
        {doc.narrativeHtml
          ? <Html html={doc.narrativeHtml} className="narrative" />
          : <p className="muted">Der unterschriebene Text ist für diese Einwilligung nicht gespeichert.</p>}
        <section className="sigrow">
          <SignatureBox title="Patientin / Patient" sig={doc.patientSignature} who="patient" />
          <SignatureBox title="Aufklärende Person" sig={doc.countersignature} who="counter" />
        </section>
      </article>
    </main>
  );
}
