import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// One origin in development too, so cookies and the server's Origin check work
// exactly as they do behind nginx. The Host header is passed on unchanged.
const proxy = { '/api': { target: process.env.LIVELIGHT_API ?? 'http://localhost:8080', ws: true } }

export default defineConfig({
  plugins: [react()],
  server: { port: 5173, proxy },
  preview: { proxy },
})
