import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => ({
  base: '/admin/',
  plugins: [react()],
  server: { proxy: { '/api': { target: loadEnv(mode, '.', '').API_PROXY_TARGET || 'http://localhost:8080', changeOrigin: true } } },
}))
