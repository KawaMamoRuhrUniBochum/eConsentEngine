import { useEffect, useState } from 'react';
import { createApi } from './api.js';
import { API_BASE } from './config.js';
import PatientFlow from './PatientFlow.jsx';
import StaffStart from './StaffStart.jsx';

const api = createApi(API_BASE);

/** "#/s/<sessionId>" is the patient's tablet, everything else is the staff page. */
export function routeOf(hash) {
  const m = /^#\/s\/([^/?#]+)/.exec(hash ?? '');
  return m ? { name: 'patient', sessionId: decodeURIComponent(m[1]) } : { name: 'staff' };
}

export default function App() {
  const [route, setRoute] = useState(() => routeOf(location.hash));
  useEffect(() => {
    const on = () => setRoute(routeOf(location.hash));
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  return route.name === 'patient'
    ? <PatientFlow key={route.sessionId} sessionId={route.sessionId} api={api} />
    : <StaffStart api={api} apiBase={API_BASE} />;
}
