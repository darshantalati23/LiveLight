import { lazy, Suspense, useEffect } from 'react'
import { Route, Routes, useLocation } from 'react-router'
import { HomePage, PracticePage } from '../features/home/HomePage'
import { JoinPage } from '../features/join/JoinPage'
import { PlayPage } from '../features/play/PlayPage'
import { NotFoundPage } from './Shell'

// Each role loads only its own screens: a phone never downloads the host desk.
const CreatePage = lazy(() => import('../features/create/CreatePage').then((m) => ({ default: m.CreatePage })))
const HostPage = lazy(() => import('../features/host/HostPage').then((m) => ({ default: m.HostPage })))
const CohostPage = lazy(() => import('../features/host/HostPage').then((m) => ({ default: m.CohostPage })))
const DisplayPage = lazy(() => import('../features/display/DisplayPage').then((m) => ({ default: m.DisplayPage })))
const SpectatorPage = lazy(() => import('../features/spectate/SpectatorPage').then((m) => ({ default: m.SpectatorPage })))
const WorkspacePage = lazy(() => import('../features/workspace/WorkspacePage').then((m) => ({ default: m.WorkspacePage })))
const RecoverPage = lazy(() => import('../features/workspace/WorkspacePage').then((m) => ({ default: m.RecoverPage })))
const ReportPage = lazy(() => import('../features/workspace/ReportPage').then((m) => ({ default: m.ReportPage })))
const ReplayPage = lazy(() => import('../features/workspace/ReplayPage').then((m) => ({ default: m.ReplayPage })))
const AdminPage = lazy(() => import('../features/admin/AdminPage').then((m) => ({ default: m.AdminPage })))
const LabPage = lazy(() => import('../features/lab/LabPage').then((m) => ({ default: m.LabPage })))
const ScenarioPage = import.meta.env.DEV
  ? lazy(() => import('../features/dev/ScenarioPage').then((m) => ({ default: m.ScenarioPage })))
  : null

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
        <Route path="/cohost/:code/:token" element={<CohostPage />} />
        <Route path="/display/:code" element={<DisplayPage />} />
        <Route path="/watch/:code" element={<SpectatorPage />} />
        <Route path="/workspace" element={<WorkspacePage />} />
        <Route path="/recover" element={<RecoverPage />} />
        <Route path="/reports/:code" element={<ReportPage />} />
        <Route path="/replay/:code" element={<ReplayPage />} />
        <Route path="/admin/:section?" element={<AdminPage />} />
        <Route path="/design/:section?" element={<LabPage />} />
        {ScenarioPage && <Route path="/dev/scenarios" element={<ScenarioPage />} />}
        <Route path="*" element={<NotFoundPage />} />
      </Routes>
    </Suspense>
  )
}
