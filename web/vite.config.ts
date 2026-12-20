import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig(({ mode }) => {
  const target = loadEnv(mode, '.', 'RESTOREJURY_').RESTOREJURY_API_ORIGIN
  return {
    plugins: [react()],
    html: { cspNonce: '__RESTOREJURY_NONCE__' },
    build: { assetsInlineLimit: 0 },
    server: { proxy: target ? { '/api': target, '/session': target, '/oauth2': target, '/login': target, '/logout': target } : undefined },
  }
})
