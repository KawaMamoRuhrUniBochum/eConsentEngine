import { Fragment, useState } from 'react';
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
          {sig.dynamics && (
            <details className="sigdyn" data-testid={`dyn-${who}`}>
              <summary>{sig.dynamics.text}</summary>
              <dl>
                <dt>Quelle</dt><dd>{sig.dynamics.source === 'pad' ? 'Unterschriftenpad' : 'Stift / Finger am Tablet'}</dd>
                <dt>Abtastrate</dt><dd>{sig.dynamics.samplesPerSecond} Punkte/s</dd>
                <dt>Drehung / Kontaktfläche</dt><dd>{sig.dynamics.twist ? 'erfasst' : 'nicht verfügbar'} / {sig.dynamics.contactSize ? 'erfasst' : 'nicht verfügbar'}</dd>
                {Object.entries(sig.dynamics.device ?? {}).map(([k, v]) => <Fragment key={k}><dt>{k}</dt><dd>{v}</dd></Fragment>)}
                <dt>SHA-256 der Strichdaten</dt><dd className="mono">{sig.dynamics.sha256}</dd>
              </dl>
            </details>
          )}
        </>
      ) : <p className="muted pending" data-testid={`pending-${who}`}>Noch nicht unterschrieben</p>}
      {children}
    </div>
  );
}

/** One consent: signed text, both signatures, print copy, FHIR resource. */
export default function ConsentDetail({ api, id }) {
  const canCountersign = useCan('DOCTOR');
  const canRevoke = useCan('STAFF');
  const [revocation, setRevocation] = useState(null);
  const [revokeError, setRevokeError] = useState(null);
  const { data: doc, error, loading, reload } = useLoad(() => api.getDocument(id), [id]);
  const [fhir, setFhir] = useState(null);
  const [fhirError, setFhirError] = useState(null);

  const startRevocation = async () => {
    setRevokeError(null);
    try {
      const s = await api.startRevocation(id);
      setRevocation({ ...s, link: `${location.origin}${location.pathname}#/s/${s.sessionId}` });
      reload();
    } catch (e) { setRevokeError(describeStaffError(e)); }
  };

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
        <p>
          <Chip tone={w.tone} testid="detail-state">{w.label}</Chip>
          {c.revokesConsentId && <> <Chip tone="bad" testid="detail-is-revocation">Widerruf</Chip></>}
          {c.revocationConsentId && <> <Chip tone="bad" testid="detail-revoked">Widerruf liegt vor</Chip></>}
        </p>
        {c.revokesConsentId && (
          <p className="muted" data-testid="revokes-link">Widerruf der <a href={`#/consents/${encodeURIComponent(c.revokesConsentId)}`}>Einwilligung Nr. {c.revokesConsentId.slice(0, 8)}</a></p>
        )}
        {c.revocationConsentId && (
          <p className="muted" data-testid="revoked-link">Widerrufen durch <a href={`#/consents/${encodeURIComponent(c.revocationConsentId)}`}>Widerruf Nr. {c.revocationConsentId.slice(0, 8)}</a>. Gültig ist der Stand dieses Widerrufs.</p>
        )}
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
        {c.workflowState === 'COMPLETE' && canRevoke && !c.revocationSessionId && !revocation && (
          <div className="panel" data-testid="revoke-panel">
            <h2>Widerruf</h2>
            <p>Wenn die Patientin / der Patient die Einwilligung ganz oder teilweise widerrufen möchte, starten Sie hier die Unterschrift am Tablet.</p>
            <button type="button" className="btn" onClick={startRevocation} data-testid="start-revocation">Widerruf starten</button>
          </div>
        )}
        {revocation && (
          <div className="panel ok" data-testid="revocation-started">
            <h2>Widerruf gestartet</h2>
            <p>Geben Sie das Tablet der Patientin / dem Patienten. Gültig bis {formatDateTime(revocation.expiresAt)}.</p>
            <p><code className="link" data-testid="revocation-link">{revocation.link}</code></p>
            <div className="actions tight">
              <button type="button" className="btn primary" onClick={() => { location.hash = `#/s/${revocation.sessionId}`; }} data-testid="open-revocation">Auf diesem Tablet öffnen</button>
              <button type="button" className="btn" onClick={() => navigator.clipboard?.writeText(revocation.link)}>Link kopieren</button>
            </div>
          </div>
        )}
        {!revocation && c.revocationSessionId && !c.revocationConsentId && (
          <p className="panel" data-testid="revocation-pending">Ein Widerruf wurde gestartet, die Patientin / der Patient hat noch nicht unterschrieben (Sitzung {c.revocationSessionId.slice(0, 8)}). Unter „Offene Sitzungen“ kann er abgebrochen werden.</p>
        )}
        <ErrorPanel info={revokeError} />
        {c.workflowState === 'COMPLETE' && <PdfPanel api={api} id={c.id} />}
        <ErrorPanel info={fhirError} />
        {fhir && <pre className="fhir" data-testid="fhir">{fhir}</pre>}
      </div>

      <article className="printdoc" data-testid="printdoc">
        <header className="printhead">
          <h2>{c.revokesConsentId ? 'Widerruf der Einwilligung' : 'Einwilligungserklärung'}</h2>
          <p><strong>{c.patientName || '—'}</strong> · {c.patientRef}<br />
            {c.institutionName} · {c.templateKey}<br />
            Erklärung vom {formatDateTime(c.signedAt)} · Nr. {c.id}</p>
        </header>
        {doc.revocationHtml
          ? <Html html={doc.revocationHtml} className="narrative" />
          : doc.narrativeHtml
          ? <Html html={doc.narrativeHtml} className="narrative" />
          : <p className="muted">Der unterschriebene Text ist für diese Einwilligung nicht gespeichert.</p>}
        <section className="sigrow">
          {doc.guardianCount
            ? (
              <>
                <SignatureBox title={doc.guardianCount === 2 ? 'Sorgeberechtigte/r 1' : 'Sorgeberechtigte/r'} sig={doc.patientSignature} who="patient" />
                {doc.guardianCount === 2 && <SignatureBox title="Sorgeberechtigte/r 2" sig={doc.secondSignature} who="patient2" />}
              </>
            )
            : <SignatureBox title="Patientin / Patient" sig={doc.patientSignature} who="patient" />}
          <SignatureBox title="Aufklärende Person" sig={doc.countersignature} who="counter" />
        </section>
      </article>
    </main>
  );
}
