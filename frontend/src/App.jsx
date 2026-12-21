import { useEffect, useState } from 'react';
import { createApi } from './api.js';
import { API_BASE } from './config.js';
import AdminAudit from './AdminAudit.jsx';
import AdminUsers from './AdminUsers.jsx';
import AdminDelivery from './AdminDelivery.jsx';
import AdminCatalog from './AdminCatalog.jsx';
import AdminWithdrawal from './AdminWithdrawal.jsx';
import AdminVersion from './AdminVersion.jsx';
import AdminVersions from './AdminVersions.jsx';
import AuthGate, { Account, useAuth } from './AuthGate.jsx';
import ConsentDetail from './ConsentDetail.jsx';
import ConsentList from './ConsentList.jsx';
import Countersign from './Countersign.jsx';
import PatientFlow from './PatientFlow.jsx';
import SessionList from './SessionList.jsx';
import StaffLayout from './StaffLayout.jsx';
import StaffStart from './StaffStart.jsx';
import VerifyPdf from './VerifyPdf.jsx';
import { canView, homeHash } from './auth.js';
import { routeOf } from './staff.js';

const api = createApi(API_BASE);

export { routeOf };

function Page({ route }) {
  const auth = useAuth();
  if (auth && (!canView(route.name, auth.user.roles) || (route.name === 'adminUsers' && auth.user.mode === 'oidc'))) {
    return (
      <main className="page staffpage" data-testid="no-access">
        <h1 className="page-title">Kein Zugriff</h1>
        <p>Ihre Rolle darf diese Seite nicht öffnen.</p>
        <a className="btn primary" href={homeHash(auth.user.roles)}>Zur Startseite</a>
      </main>
    );
  }
  switch (route.name) {
    case 'consents': return <ConsentList api={api} />;
    case 'consent': return <ConsentDetail key={route.id} api={api} id={route.id} />;
    case 'countersign': return <Countersign key={route.id} api={api} id={route.id} />;
    case 'sessions': return <SessionList api={api} />;
    case 'verify': return <VerifyPdf api={api} />;
    case 'admin': return <AdminVersions api={api} />;
    case 'adminVersion': return <AdminVersion key={route.id} api={api} id={route.id} />;
    case 'adminDelivery': return <AdminDelivery api={api} />;
    case 'adminValidity': return <AdminCatalog api={api} />;
    case 'adminWithdrawal': return <AdminWithdrawal api={api} />;
    case 'adminUsers': return <AdminUsers api={api} />;
    case 'audit': return <AdminAudit api={api} />;
    case 'account': return <Account api={api} />;
    default: return <StaffStart api={api} apiBase={API_BASE} />;
  }
}

export default function App() {
  const [route, setRoute] = useState(() => routeOf(location.hash));
  useEffect(() => {
    const on = () => setRoute(routeOf(location.hash));
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  // The patient's tablet has no staff menu: the patient cannot wander into other patients' data.
  if (route.name === 'patient') return <PatientFlow key={route.sessionId} sessionId={route.sessionId} api={api} />;
  return (
    <AuthGate api={api}>
      <StaffLayout route={route} api={api}><Page route={route} /></StaffLayout>
    </AuthGate>
  );
}
