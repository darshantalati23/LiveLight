/** Pages that only make sense with simulated data. Not part of a live build. */
import { lazy } from 'react'
import { Route, Routes } from 'react-router'
import { NotFoundPage } from './Shell'

const CohostPage = lazy(() => import('../features/host/CohostPage').then((m) => ({ default: m.CohostPage })))
const WorkspacePage = lazy(() => import('../features/workspace/WorkspacePage').then((m) => ({ default: m.WorkspacePage })))
const ReportPage = lazy(() => import('../features/workspace/ReportPage').then((m) => ({ default: m.ReportPage })))
const ReplayPage = lazy(() => import('../features/workspace/ReplayPage').then((m) => ({ default: m.ReplayPage })))
const AdminPage = lazy(() => import('../features/admin/AdminPage').then((m) => ({ default: m.AdminPage })))
const LabPage = lazy(() => import('../features/lab/LabPage').then((m) => ({ default: m.LabPage })))
const ScenarioPage = lazy(() => import('../features/dev/ScenarioPage').then((m) => ({ default: m.ScenarioPage })))

export function DemoRoutes() {
  return (
    <Routes>
      <Route path="/cohost/:code/:token" element={<CohostPage />} />
      <Route path="/workspace" element={<WorkspacePage />} />
      <Route path="/reports/:code" element={<ReportPage />} />
      <Route path="/replay/:code" element={<ReplayPage />} />
      <Route path="/admin/:section?" element={<AdminPage />} />
      <Route path="/design/:section?" element={<LabPage />} />
      <Route path="/dev/scenarios" element={<ScenarioPage />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
