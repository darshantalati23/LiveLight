import { defineConfig, devices } from '@playwright/test'

// Needs a built server jar and an empty-able PostgreSQL database. See docs/testing.md.
// --bypass-lock: Vite otherwise refuses two previews of one project.
const desktop = process.env.LIVELIGHT_BROWSER === 'firefox' ? devices['Desktop Firefox']
  : process.env.LIVELIGHT_BROWSER === 'webkit' ? devices['Desktop Safari'] : devices['Desktop Chrome']

// Set to the address of a running Compose cluster (docs/testing.md) to play the distributed demonstration instead.
const cluster = process.env.LIVELIGHT_CLUSTER_URL

export default defineConfig({
  testDir: 'e2e',
  // One server process is shared, and one test restarts it.
  workers: 1,
  forbidOnly: !!process.env.CI,
  timeout: 90_000,
  expect: { timeout: 15_000 },
  // WebKit on a busy CI machine now and then hangs. A second try is reported as flaky, not hidden.
  retries: process.env.CI && process.env.LIVELIGHT_BROWSER === 'webkit' ? 1 : 0,
  // "github" names the failed test on the run's page.
  reporter: [['list'], ['html', { open: 'never' }], ...(process.env.CI ? [['github'] as const] : [])],
  use: { trace: 'retain-on-failure' },
  projects: cluster ? [{ name: 'cluster', testMatch: 'cluster.spec.ts', use: { ...desktop, baseURL: cluster } }] : [
    { name: 'live', testMatch: ['live.spec.ts', 'events.spec.ts', 'drafts.spec.ts'], use: { ...desktop, baseURL: 'http://localhost:4173' } },
    { name: 'demo', testMatch: 'demo.spec.ts', use: { ...desktop, baseURL: 'http://localhost:4174' } },
  ],
  webServer: cluster ? undefined : [
    { command: 'npm run build && npx vite preview --port 4173 --strictPort --bypass-lock', url: 'http://localhost:4173', env: { LIVELIGHT_API: 'http://127.0.0.1:18080' }, timeout: 120_000 },
    { command: 'npm run build:demo && npx vite preview --outDir dist-demo --port 4174 --strictPort --bypass-lock', url: 'http://localhost:4174', timeout: 120_000 },
  ],
})
