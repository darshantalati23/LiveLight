import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import '@fontsource-variable/archivo/wdth.css'
import '@fontsource/ibm-plex-mono/500.css'
import '@fontsource/ibm-plex-mono/600.css'
import './design/tokens.css'
import './design/base.css'
import './design/components.css'
import { App } from './app/App'
import { ErrorBoundary } from './app/ErrorBoundary'
import { ToastProvider } from './components/Toasts'
import { bindService } from './services/hooks'

// Chosen once, at build time. A live page never falls back to the simulation.
// Tested inline rather than with isDemo: only then does the bundler leave the
// unused import, and all it pulls in, out of the build.
bindService(import.meta.env.MODE === 'demo' ? (await import('./services/mock/demoService')).demoService : (await import('./services/live/liveService')).liveService)

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      <ToastProvider>
        <ErrorBoundary>
          <App />
        </ErrorBoundary>
      </ToastProvider>
    </BrowserRouter>
  </StrictMode>,
)
