import { useEffect, useState } from 'react';
import { createApi } from './api.js';
import { API_BASE } from './config.js';
import AdminDelivery from './AdminDelivery.jsx';
import AdminCatalog from './AdminCatalog.jsx';
import AdminVersion from './AdminVersion.jsx';
import AdminVersions from './AdminVersions.jsx';
import ConsentDetail from './ConsentDetail.jsx';
import ConsentList from './ConsentList.jsx';
import Countersign from './Countersign.jsx';
import PatientFlow from './PatientFlow.jsx';
import SessionList from './SessionList.jsx';
import Settings from './Settings.jsx';
import StaffLayout from './StaffLayout.jsx';
import StaffStart from './StaffStart.jsx';
import VerifyPdf from './VerifyPdf.jsx';
import { routeOf } from './staff.js';

const api = createApi(API_BASE);

export { routeOf };

function Page({ route }) {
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
    case 'settings': return <Settings apiBase={API_BASE} />;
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
  return <StaffLayout route={route} api={api}><Page route={route} /></StaffLayout>;
}
