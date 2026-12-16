// Backend address. Override with VITE_API_BASE in .env.local. The backend's CorsConfig allows
// http://localhost:5173, so the dev server and `npm run preview` must run on that port.
export const API_BASE = (import.meta.env?.VITE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '');
