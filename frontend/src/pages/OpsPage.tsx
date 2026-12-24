import { useCallback, useEffect, useRef, useState } from 'react'
import L from 'leaflet'
import {
  Activity,
  AlertTriangle,
  Layers,
  RefreshCw,
  Route,
  ShieldCheck,
  Zap,
} from 'lucide-react'
import { apiFetch, geohashBounds } from '../lib/api'
import { formatElapsed, formatEta, formatTime } from '../lib/format'
import { useSession } from '../lib/session'
import { useSseStream } from '../lib/useSse'
import type {
  DelayAlert,
  OpsOrder,
  OpsOverview,
  OpsRestaurant,
  OpsRider,
  SurgeResponse,
  TrackingEvent,
} from '../types/api'
import { CopyId, DelayBadge, EmptyState, Spinner, StatusBadge } from '../components/ui'
import { AuthModal } from '../components/AuthModal'

const DEFAULT_CENTER: [number, number] = [12.9716, 77.5946]
const TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'

interface StreamLogEntry {
  id: string
  event: string
  detail: string
  time: string
}

export function OpsPage() {
  const { sessions, pushApiError } = useSession()
  const adminToken = sessions.admin?.token ?? null

  const [authOpen, setAuthOpen] = useState(false)
  const [loading, setLoading] = useState(false)
  const [overview, setOverview] = useState<OpsOverview | null>(null)
  const [riders, setRiders] = useState<OpsRider[]>([])
  const [restaurants, setRestaurants] = useState<OpsRestaurant[]>([])
  const [orders, setOrders] = useState<OpsOrder[]>([])
  const [delays, setDelays] = useState<DelayAlert[]>([])
  const [surge, setSurge] = useState<SurgeResponse | null>(null)
  const [streamLog, setStreamLog] = useState<StreamLogEntry[]>([])

  const [showSurge, setShowSurge] = useState(true)
  const [showRoutes, setShowRoutes] = useState(true)
  const [railTab, setRailTab] = useState<'delays' | 'orders' | 'stream'>('delays')

  const mapContainerRef = useRef<HTMLDivElement | null>(null)
  const mapRef = useRef<L.Map | null>(null)
  const layerGroupRef = useRef<L.LayerGroup | null>(null)
  const surgeLayerRef = useRef<L.LayerGroup | null>(null)
  const routeLayerRef = useRef<L.LayerGroup | null>(null)
  const riderMarkersRef = useRef<Map<string, L.CircleMarker>>(new Map())

  const fetchAll = useCallback(async () => {
    if (!adminToken) return
    setLoading(true)
    try {
      const [ov, rd, rs, od, dl, sg] = await Promise.all([
        apiFetch<OpsOverview>('/api/ops/overview', { token: adminToken }),
        apiFetch<OpsRider[]>('/api/ops/riders', { token: adminToken }),
        apiFetch<OpsRestaurant[]>('/api/ops/restaurants', { token: adminToken }),
        apiFetch<OpsOrder[]>('/api/ops/orders', { token: adminToken }),
        apiFetch<DelayAlert[]>('/api/ops/delays', { token: adminToken }),
        apiFetch<SurgeResponse>('/api/ops/surge', { token: adminToken }),
      ])
      setOverview(ov.data)
      setRiders(rd.data)
      setRestaurants(rs.data)
      setOrders(od.data)
      setDelays(dl.data)
      setSurge(sg.data)
    } catch (err) {
      pushApiError(err, 'Failed to load operations snapshot')
    } finally {
      setLoading(false)
    }
  }, [adminToken, pushApiError])

  useEffect(() => {
    void fetchAll()
    if (!adminToken) return
    const id = window.setInterval(() => {
      void fetchAll()
    }, 6000)
    return () => window.clearInterval(id)
  }, [adminToken, fetchAll])

  // Single multiplexed SSE connection for the entire city map
  const handleStreamEvent = useCallback((eventName: string, data: TrackingEvent) => {
    if (eventName === 'rider.location' && data.rider_id && data.lat != null && data.lng != null) {
      setRiders((prev) => {
        const idx = prev.findIndex((r) => r.id === data.rider_id)
        if (idx === -1) return prev
        const next = [...prev]
        next[idx] = {
          ...next[idx],
          online: true,
          lat: data.lat,
          lng: data.lng,
          speed_kmh: data.speed_mps != null ? Math.round(data.speed_mps * 3.6 * 10) / 10 : next[idx].speed_kmh,
          last_seen_seconds_ago: 0,
        }
        return next
      })
      const existingMarker = riderMarkersRef.current.get(data.rider_id)
      if (existingMarker) {
        existingMarker.setLatLng([data.lat, data.lng])
      }
    }

    const detail =
      eventName === 'rider.location'
        ? `${data.rider_id?.slice(0, 9)} → ${data.lat?.toFixed(4)}, ${data.lng?.toFixed(4)}`
        : eventName === 'order.assigned'
          ? `${data.order_id?.slice(0, 9)} assigned to ${data.rider_id?.slice(0, 9)}${data.batched ? ' (batched)' : ''}`
          : eventName === 'order.status'
            ? `${data.order_id?.slice(0, 9)} → ${data.status}`
            : eventName === 'offer.created'
              ? `Offer sent to ${data.rider_id?.slice(0, 9)} for ${data.order_id?.slice(0, 9)}`
              : 'Connected to live ops stream'

    setStreamLog((prev) =>
      [
        {
          id: `${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          event: eventName,
          detail,
          time: formatTime(data.timestamp),
        },
        ...prev,
      ].slice(0, 40),
    )

    if (eventName === 'order.status' || eventName === 'order.assigned') {
      void fetchAll()
    }
  }, [fetchAll])

  const sseStatus = useSseStream(adminToken ? '/api/ops/stream' : null, adminToken, handleStreamEvent)

  // Initialize Leaflet map once
  useEffect(() => {
    if (!mapContainerRef.current || mapRef.current) return
    const map = L.map(mapContainerRef.current, {
      center: DEFAULT_CENTER,
      zoom: 13,
      zoomControl: true,
    })
    L.tileLayer(TILE_URL, {
      attribution: '&copy; OpenStreetMap contributors',
      maxZoom: 19,
    }).addTo(map)
    surgeLayerRef.current = L.layerGroup().addTo(map)
    routeLayerRef.current = L.layerGroup().addTo(map)
    layerGroupRef.current = L.layerGroup().addTo(map)
    mapRef.current = map
    const resizeTimer = window.setTimeout(() => map.invalidateSize(), 150)
    const onResize = () => map.invalidateSize()
    window.addEventListener('resize', onResize)
    return () => {
      window.clearTimeout(resizeTimer)
      window.removeEventListener('resize', onResize)
      map.remove()
      mapRef.current = null
      riderMarkersRef.current.clear()
    }
  }, [adminToken])

  // Render surge heatmap rectangles
  useEffect(() => {
    const group = surgeLayerRef.current
    if (!group) return
    group.clearLayers()
    if (!showSurge || !surge) return

    for (const cell of surge.cells) {
      const m = cell.surge_multiplier
      const fill = m >= 1.8 ? '#DC2626' : m >= 1.3 ? '#F59E0B' : '#94A3B8'
      const opacity = m >= 1.8 ? 0.16 : m >= 1.3 ? 0.12 : 0.05
      const rect = L.rectangle(geohashBounds(cell.cell), {
        color: fill,
        weight: 1,
        opacity: 0.35,
        fillColor: fill,
        fillOpacity: opacity,
      })
      rect.bindTooltip(
        `<div style="font-size:11px"><strong>Cell ${cell.cell}</strong> · ${m.toFixed(2)}×<br/>Waiting: ${cell.waiting_orders} · Free riders: ${cell.available_riders}</div>`,
        { sticky: true },
      )
      rect.addTo(group)
    }
  }, [showSurge, surge])

  // Render active order pickup -> drop routes (dashed vermilion for batched!)
  useEffect(() => {
    const group = routeLayerRef.current
    if (!group) return
    group.clearLayers()
    if (!showRoutes) return

    for (const o of orders) {
      if (o.status === 'DELIVERED' || o.status === 'CANCELLED') continue
      const isBatched = o.batched
      const line = L.polyline(
        [
          [o.pickup.lat, o.pickup.lng],
          [o.drop.lat, o.drop.lng],
        ],
        {
          color: isBatched ? '#DC2626' : '#4F46E5',
          weight: isBatched ? 2.5 : 1.75,
          opacity: isBatched ? 0.85 : 0.45,
          dashArray: isBatched ? '6 5' : undefined,
        },
      )
      line.bindTooltip(
        `${o.id.slice(0, 12)} · ${o.status}${isBatched ? ' · BATCHED' : ''}`,
        { sticky: true },
      )
      line.addTo(group)

      L.circleMarker([o.drop.lat, o.drop.lng], {
        radius: 3.5,
        color: '#FFFFFF',
        weight: 1,
        fillColor: isBatched ? '#DC2626' : '#4F46E5',
        fillOpacity: 0.9,
      }).addTo(group)
    }
  }, [showRoutes, orders])

  // Render restaurants and riders
  useEffect(() => {
    const group = layerGroupRef.current
    if (!group) return
    group.clearLayers()
    riderMarkersRef.current.clear()

    for (const r of restaurants) {
      if (r.lat == null || r.lng == null) continue
      const icon = L.divIcon({
        className: '',
        html: `<div style="width:20px;height:20px;border-radius:5px;background:#111317;color:#fff;font-size:10px;font-weight:700;display:flex;align-items:center;justify-content:center;border:1.5px solid #fff;box-shadow:0 1px 4px rgba(0,0,0,0.22);">R</div>`,
        iconSize: [20, 20],
        iconAnchor: [10, 10],
      })
      L.marker([r.lat, r.lng], { icon })
        .bindPopup(`<div style="font-weight:600">${r.name}</div><div style="font-family:monospace;font-size:10px;color:#64748b">${r.id}</div>`)
        .addTo(group)
    }

    for (const rd of riders) {
      if (rd.lat == null || rd.lng == null) continue
      const color = !rd.online
        ? '#94A3B8'
        : rd.active_orders >= rd.max_capacity
          ? '#DC2626'
          : rd.active_orders > 0
            ? '#D97706'
            : '#059669'
      const marker = L.circleMarker([rd.lat, rd.lng], {
        radius: rd.online ? 7 : 5,
        color: '#FFFFFF',
        weight: 2,
        fillColor: color,
        fillOpacity: rd.online ? 1 : 0.65,
      })
      marker.bindPopup(
        `<div style="min-width:150px">
          <div style="font-weight:600;margin-bottom:2px">${rd.name}</div>
          <div style="font-family:monospace;font-size:10px;color:#64748b;margin-bottom:4px">${rd.id}</div>
          <div style="display:flex;justify-content:space-between"><span>Status</span><strong>${rd.online ? 'Online' : 'Offline'}</strong></div>
          <div style="display:flex;justify-content:space-between"><span>Load</span><strong>${rd.active_orders}/${rd.max_capacity}</strong></div>
          <div style="display:flex;justify-content:space-between"><span>Speed</span><strong>${rd.speed_kmh ?? '—'} km/h</strong></div>
          <div style="display:flex;justify-content:space-between"><span>Last ping</span><strong>${rd.last_seen_seconds_ago != null ? rd.last_seen_seconds_ago + 's ago' : 'Never'}</strong></div>
        </div>`,
      )
      marker.addTo(group)
      riderMarkersRef.current.set(rd.id, marker)
    }
  }, [restaurants, riders])

  if (!adminToken) {
    return (
      <div className="flex flex-1 items-center justify-center p-8">
        <div className="max-w-md w-full">
          <EmptyState
            icon={<ShieldCheck className="h-5 w-5" />}
            title="Admin authentication required"
            description="The Dispatch Command Center connects to role-protected /api/ops/* endpoints and the live citywide SSE stream. Sign in with your bootstrapped APP_ADMIN_EMAIL account."
            action={
              <button
                onClick={() => setAuthOpen(true)}
                className="rounded-lg bg-slate-900 px-4 py-2 text-xs font-semibold text-white hover:bg-slate-800 transition"
              >
                Sign in as Admin
              </button>
            }
          />
          <AuthModal open={authOpen} defaultTab="login" onClose={() => setAuthOpen(false)} />
        </div>
      </div>
    )
  }

  return (
    <div className="flex h-full flex-col">
      {/* Compact SaaS Top Header */}
      <header className="flex h-14 shrink-0 items-center justify-between border-b border-slate-200 bg-white px-5">
        <div className="flex items-center gap-3">
          <h1 className="text-[15px] font-semibold tracking-tight text-slate-900">Dispatch Command Center</h1>
          <span
            className={`inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium ${
              sseStatus === 'open'
                ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
                : sseStatus === 'connecting'
                  ? 'border-amber-200 bg-amber-50 text-amber-700'
                  : 'border-slate-200 bg-slate-50 text-slate-500'
            }`}
          >
            <span
              className={`h-1.5 w-1.5 rounded-full ${
                sseStatus === 'open' ? 'bg-emerald-500 animate-pulse' : sseStatus === 'connecting' ? 'bg-amber-500' : 'bg-slate-400'
              }`}
            />
            {sseStatus === 'open' ? 'Stream live' : sseStatus === 'connecting' ? 'Connecting' : 'Polling'}
          </span>
        </div>

        <div className="flex items-center gap-2">
          <button
            onClick={() => setShowSurge((v) => !v)}
            className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1.5 text-xs font-medium transition ${
              showSurge
                ? 'border-amber-300 bg-amber-50 text-amber-900'
                : 'border-slate-200 bg-white text-slate-600 hover:bg-slate-50'
            }`}
          >
            <Layers className="h-3.5 w-3.5" />
            Surge Grid
          </button>
          <button
            onClick={() => setShowRoutes((v) => !v)}
            className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1.5 text-xs font-medium transition ${
              showRoutes
                ? 'border-indigo-300 bg-indigo-50 text-indigo-900'
                : 'border-slate-200 bg-white text-slate-600 hover:bg-slate-50'
            }`}
          >
            <Route className="h-3.5 w-3.5" />
            Routes
          </button>
          <button
            onClick={() => void fetchAll()}
            disabled={loading}
            className="inline-flex items-center gap-1.5 rounded-md border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-60 transition"
          >
            {loading ? <Spinner className="h-3.5 w-3.5" /> : <RefreshCw className="h-3.5 w-3.5" />}
            Refresh
          </button>
        </div>
      </header>

      {/* Hairline KPI Strip */}
      <section className="grid shrink-0 grid-cols-5 divide-x divide-slate-200 border-b border-slate-200 bg-white">
        <KpiCell label="Active orders" value={String(overview?.total_active_orders ?? 0)} sub={`${overview?.exhausted_jobs ?? 0} exhausted`} />
        <KpiCell
          label="Online riders"
          value={`${overview?.online_riders ?? 0}`}
          sub={`${overview?.busy_riders ?? 0} carrying · ${overview?.total_riders ?? 0} total`}
        />
        <KpiCell
          label="Avg dispatch"
          value={overview?.avg_dispatch_latency_ms != null ? `${overview.avg_dispatch_latency_ms} ms` : '—'}
          sub="READY → assigned"
        />
        <KpiCell
          label="Delayed orders"
          value={String(overview?.delayed_orders ?? 0)}
          sub={delays.length > 0 ? 'Needs attention' : 'All within SLA'}
          alert={(overview?.delayed_orders ?? 0) > 0}
          onClick={() => setRailTab('delays')}
        />
        <KpiCell
          label="Peak surge"
          value={`${(overview?.max_surge_multiplier ?? 1).toFixed(2)}×`}
          sub={`${surge?.total_waiting_orders ?? 0} waiting · ${surge?.total_available_riders ?? 0} free`}
          accent={(overview?.max_surge_multiplier ?? 1) >= 1.5}
        />
      </section>

      {/* Main Split Workspace: Live Map + Tabbed Operations Rail */}
      <div className="flex min-h-0 flex-1">
        <div className="relative min-w-0 flex-1">
          <div ref={mapContainerRef} className="h-full w-full" />
          {/* Subtle map legend */}
          <div className="pointer-events-none absolute bottom-3 left-3 z-[400] flex items-center gap-3 rounded-lg border border-slate-200 bg-white/95 px-3 py-1.5 text-[11px] text-slate-600 shadow-card backdrop-blur-sm">
            <LegendDot color="#059669" label="Free" />
            <LegendDot color="#D97706" label="1 order" />
            <LegendDot color="#DC2626" label="Full / Batched" />
            <LegendDot color="#94A3B8" label="Offline" />
            <span className="h-3 w-px bg-slate-200" />
            <span className="inline-flex items-center gap-1.5">
              <span className="inline-block w-4 border-t-2 border-dashed border-brand-500" />
              Batched route
            </span>
          </div>
        </div>

        {/* Right Ops Rail */}
        <aside className="flex w-[370px] shrink-0 flex-col border-l border-slate-200 bg-white">
          <div className="flex border-b border-slate-200 px-3 pt-2">
            {[
              { id: 'delays' as const, label: `Delays (${delays.length})`, icon: AlertTriangle },
              { id: 'orders' as const, label: `Orders (${orders.length})`, icon: Activity },
              { id: 'stream' as const, label: 'Live Log', icon: Zap },
            ].map((t) => {
              const Icon = t.icon
              const active = railTab === t.id
              return (
                <button
                  key={t.id}
                  onClick={() => setRailTab(t.id)}
                  className={`inline-flex flex-1 items-center justify-center gap-1.5 border-b-2 py-2.5 text-xs font-medium transition ${
                    active ? 'border-brand-500 text-slate-900' : 'border-transparent text-slate-500 hover:text-slate-800'
                  }`}
                >
                  <Icon className="h-3.5 w-3.5" />
                  {t.label}
                </button>
              )
            })}
          </div>

          <div className="flex-1 overflow-y-auto">
            {railTab === 'delays' && (
              delays.length === 0 ? (
                <div className="p-6 text-center text-xs text-slate-500">
                  No delayed orders right now. Delay classifications update automatically from live DB timestamps and rider GPS health.
                </div>
              ) : (
                <div className="divide-y divide-slate-100">
                  {delays.map((d) => (
                    <div key={d.order_id} className="p-3.5 hover:bg-slate-50 transition">
                      <div className="flex items-center justify-between gap-2">
                        <CopyId id={d.order_id} />
                        <DelayBadge reason={d.delay_reason} severity={d.severity} />
                      </div>
                      <p className="mt-1.5 text-xs leading-relaxed text-slate-700">{d.summary}</p>
                      <div className="mt-2 flex items-center gap-3 text-[11px] tabular-nums text-slate-400">
                        <span>{d.status}</span>
                        <span>·</span>
                        <span>Elapsed {Math.floor(d.elapsed_seconds / 60)}m {d.elapsed_seconds % 60}s</span>
                        {d.expired_offer_count > 0 && (
                          <>
                            <span>·</span>
                            <span className="text-amber-700">{d.expired_offer_count} expired</span>
                          </>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              )
            )}

            {railTab === 'orders' && (
              orders.length === 0 ? (
                <div className="p-6 text-center text-xs text-slate-500">
                  No orders yet. Provision sandbox actors and place an order from Orders &amp; Tracking.
                </div>
              ) : (
                <div className="divide-y divide-slate-100">
                  {orders.map((o) => (
                    <div key={o.id} className="p-3.5 hover:bg-slate-50 transition">
                      <div className="flex items-center justify-between gap-2">
                        <CopyId id={o.id} />
                        <StatusBadge status={o.status} />
                      </div>
                      <div className="mt-2 flex items-center justify-between text-[11px] text-slate-500">
                        <span className="tabular-nums">ETA: <strong className="text-slate-800">{formatEta(o.eta_seconds)}</strong></span>
                        <span className="tabular-nums">{formatElapsed(o.created_at)} ago</span>
                      </div>
                      <div className="mt-1.5 flex items-center gap-1.5 flex-wrap">
                        {o.batched && (
                          <span className="rounded border border-brand-100 bg-brand-50 px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-brand-700">
                            Batched {o.detour_km != null ? `+${o.detour_km} km` : ''}
                          </span>
                        )}
                        {o.delay_reason !== 'ON_TIME' && o.delay_reason !== 'CANCELLED' && (
                          <DelayBadge reason={o.delay_reason} severity={o.delay_severity} />
                        )}
                        {o.assigned_rider_id && (
                          <span className="font-mono text-[10px] text-slate-400">→ {o.assigned_rider_id.slice(0, 10)}</span>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              )
            )}

            {railTab === 'stream' && (
              streamLog.length === 0 ? (
                <div className="p-6 text-center text-xs text-slate-500">
                  Waiting for real-time events from <code className="font-mono">/api/ops/stream</code>…
                </div>
              ) : (
                <div className="divide-y divide-slate-100 font-mono text-[11px]">
                  {streamLog.map((e) => (
                    <div key={e.id} className="px-3.5 py-2.5 hover:bg-slate-50">
                      <div className="flex items-center justify-between">
                        <span className="font-semibold text-slate-800">{e.event}</span>
                        <span className="text-[10px] text-slate-400">{e.time}</span>
                      </div>
                      <div className="mt-0.5 text-slate-500 truncate">{e.detail}</div>
                    </div>
                  ))}
                </div>
              )
            )}
          </div>
        </aside>
      </div>
    </div>
  )
}

function KpiCell({
  label,
  value,
  sub,
  alert,
  accent,
  onClick,
}: {
  label: string
  value: string
  sub: string
  alert?: boolean
  accent?: boolean
  onClick?: () => void
}) {
  return (
    <div
      onClick={onClick}
      className={`px-5 py-3.5 ${onClick ? 'cursor-pointer hover:bg-slate-50' : ''} transition`}
    >
      <div className="text-[11px] font-medium text-slate-500">{label}</div>
      <div
        className={`mt-1 text-xl font-semibold tracking-tight tabular-nums ${
          alert ? 'text-rose-600' : accent ? 'text-amber-600' : 'text-slate-900'
        }`}
      >
        {value}
      </div>
      <div className="mt-0.5 text-[11px] text-slate-400 truncate">{sub}</div>
    </div>
  )
}

function LegendDot({ color, label }: { color: string; label: string }) {
  return (
    <span className="inline-flex items-center gap-1.5">
      <span className="h-2 w-2 rounded-full" style={{ backgroundColor: color }} />
      {label}
    </span>
  )
}
