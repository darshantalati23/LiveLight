import { lazy, Suspense, useEffect } from 'react'
import { Route, Routes, useLocation } from 'react-router'
import { HomePage, PracticePage } from '../features/home/HomePage'
import { JoinPage } from '../features/join/JoinPage'
import { PlayPage } from '../features/play/PlayPage'
import { NotFoundPage } from './Shell'

// Each role loads only its own screens: a phone never downloads the host desk.
const CreatePage = lazy(() => import('../features/create/CreatePage').then((m) => ({ default: m.CreatePage })))
const HostPage = lazy(() => import('../features/host/HostPage').then((m) => ({ default: m.HostPage })))
const DisplayPage = lazy(() => import('../features/display/DisplayPage').then((m) => ({ default: m.DisplayPage })))
const SpectatorPage = lazy(() => import('../features/spectate/SpectatorPage').then((m) => ({ default: m.SpectatorPage })))
const HostedPage = lazy(() => import('../features/workspace/HostedPage').then((m) => ({ default: m.HostedPage })))
const RecoverPage = lazy(() => import('../features/workspace/RecoverPage').then((m) => ({ default: m.RecoverPage })))
// Inline for the same reason as in main.tsx.
const DemoRoutes = import.meta.env.MODE === 'demo' ? lazy(() => import('./DemoRoutes').then((m) => ({ default: m.DemoRoutes }))) : null

export function App() {
  const { pathname } = useLocation()
  // Braces matter: newer browsers return a promise from scroll methods.
  useEffect(() => {
    window.scrollTo(0, 0)
  }, [pathname])
  return (
    <Suspense fallback={<p className="page muted" role="status">Loading…</p>}>
      <Routes>
        <Route path="/" element={<HomePage />} />
        <Route path="/practice" element={<PracticePage />} />
        <Route path="/join/:code?" element={<JoinPage />} />
        <Route path="/play/:code" element={<PlayPage />} />
        <Route path="/create" element={<CreatePage />} />
        <Route path="/host/:code" element={<HostPage />} />
        <Route path="/display/:code" element={<DisplayPage />} />
        <Route path="/watch/:code" element={<SpectatorPage />} />
        <Route path="/recover" element={<RecoverPage />} />
        {!DemoRoutes && <Route path="/workspace" element={<HostedPage />} />}
        <Route path="*" element={DemoRoutes ? <DemoRoutes /> : <NotFoundPage />} />
      </Routes>
    </Suspense>
  )
}
