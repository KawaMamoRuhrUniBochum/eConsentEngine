import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Port 5173 is fixed on purpose: the backend's CorsConfig only allows http://localhost:5173.
export default defineConfig({
  plugins: [react()],
  server: { port: 5173, strictPort: true, host: true },
  preview: { port: 5173, strictPort: true, host: true },
  test: { environment: 'node', include: ['src/**/*.test.js'] },
});
