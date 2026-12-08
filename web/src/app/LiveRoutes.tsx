/** Organiser and administrator pages of the real app. Who may use them is decided by the server. */
import { lazy } from 'react'
import { Route, Routes } from 'react-router'
import { NotFoundPage } from './Shell'

const AccountPage = lazy(() => import('../features/account/AccountPage').then((m) => ({ default: m.AccountPage })))
const PrivacyPage = lazy(() => import('../features/account/PrivacyPage').then((m) => ({ default: m.PrivacyPage })))
const EventsPage = lazy(() => import('../features/workspace/EventsPage').then((m) => ({ default: m.EventsPage })))
const CohostDeskPage = lazy(() => import('../features/host/CohostDeskPage').then((m) => ({ default: m.CohostDeskPage })))
const LiveReportPage = lazy(() => import('../features/workspace/LiveReportPage').then((m) => ({ default: m.LiveReportPage })))
const LiveReplayPage = lazy(() => import('../features/workspace/LiveReplayPage').then((m) => ({ default: m.LiveReplayPage })))
const ConsolePage = lazy(() => import('../features/admin/ConsolePage').then((m) => ({ default: m.ConsolePage })))

export function LiveRoutes() {
  return (
    <Routes>
      <Route path="/account/:section?" element={<AccountPage />} />
      <Route path="/privacy" element={<PrivacyPage />} />
      <Route path="/workspace" element={<EventsPage />} />
      <Route path="/cohost/:code" element={<CohostDeskPage />} />
      <Route path="/reports/:code" element={<LiveReportPage />} />
      <Route path="/replay/:code" element={<LiveReplayPage />} />
      <Route path="/admin/:section?" element={<ConsolePage />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
