import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import { SessionProvider } from './lib/session'
import { RiderTelemetryProvider } from './lib/riderTelemetry'
import { Layout } from './components/Layout'
import { OpsPage } from './pages/OpsPage'
import { TrackPage } from './pages/TrackPage'
import { KitchenPage } from './pages/KitchenPage'
import { RiderPage } from './pages/RiderPage'

export default function App() {
  return (
    <SessionProvider>
      <RiderTelemetryProvider>
        <BrowserRouter>
          <Routes>
            <Route element={<Layout />}>
              <Route path="/" element={<Navigate to="/ops" replace />} />
              <Route path="/ops" element={<OpsPage />} />
              <Route path="/track" element={<TrackPage />} />
              <Route path="/track/:orderId" element={<TrackPage />} />
              <Route path="/kitchen" element={<KitchenPage />} />
              <Route path="/rider" element={<RiderPage />} />
              <Route path="*" element={<Navigate to="/ops" replace />} />
            </Route>
          </Routes>
        </BrowserRouter>
      </RiderTelemetryProvider>
    </SessionProvider>
  )
}
