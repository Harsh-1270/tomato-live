import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import L from 'leaflet'
import {
  CheckCircle2,
  Clock,
  CreditCard,
  Plus,
  RefreshCw,
  Send,
  ShieldAlert,
  Sparkles,
  Trash2,
  ChevronDown,
  ChevronRight,
  Ban,
} from 'lucide-react'
import { apiFetch, signWebhookHmac } from '../lib/api'
import { formatEta, formatMoney, formatTime } from '../lib/format'
import { useSession } from '../lib/session'
import { useSseStream } from '../lib/useSse'
import type {
  OrderItem,
  OrderResponse,
  OrderStatus,
  SupportAskResponse,
  TrackingEvent,
} from '../types/api'
import { CopyId, DelayBadge, EmptyState, PaymentBadge, Spinner, StatusBadge } from '../components/ui'

const TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'
const STEP_ORDER: OrderStatus[] = ['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED']

interface ChatMsg {
  id: string
  role: 'user' | 'assistant'
  text: string
  meta?: SupportAskResponse
}

export function TrackPage() {
  const { orderId: paramOrderId } = useParams()
  const navigate = useNavigate()
  const {
    sessions,
    activeCustomer,
    setActiveCustomerId,
    provisionSandbox,
    pushToast,
    pushApiError,
  } = useSession()

  const [orders, setOrders] = useState<OrderResponse[]>([])
  const [selectedOrder, setSelectedOrder] = useState<OrderResponse | null>(null)
  const [riderPos, setRiderPos] = useState<{ lat: number; lng: number } | null>(null)
  const [liveEtaSec, setLiveEtaSec] = useState<number | null>(null)
  const [liveDistKm, setLiveDistKm] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)

  // Order composer state
  const [restaurantId, setRestaurantId] = useState('')
  const [items, setItems] = useState<OrderItem[]>([
    { name: 'Paneer Tikka Bowl', quantity: 1, price: 240 },
    { name: 'Garlic Naan', quantity: 2, price: 45 },
  ])
  const [idemKey, setIdemKey] = useState(() => `ord-${crypto.randomUUID().slice(0, 8)}`)
  const [dropLat, setDropLat] = useState('12.9850')
  const [dropLng, setDropLng] = useState('77.6050')

  // Sandbox webhook tester state
  const [webhookSecret, setWebhookSecret] = useState('whsec_aiopen_r2_test')
  const [lastEventId, setLastEventId] = useState<string | null>(null)

  // AI support state
  const [question, setQuestion] = useState('')
  const [chatBusy, setChatBusy] = useState(false)
  const [chat, setChat] = useState<ChatMsg[]>([])
  const [expandedFactId, setExpandedFactId] = useState<string | null>(null)

  const mapRef = useRef<L.Map | null>(null)
  const mapElRef = useRef<HTMLDivElement | null>(null)
  const mapLayerRef = useRef<L.LayerGroup | null>(null)
  const selectedIdRef = useRef<string | undefined>(paramOrderId)
  selectedIdRef.current = paramOrderId

  useEffect(() => {
    if (!restaurantId && sessions.restaurants[0]) {
      setRestaurantId(sessions.restaurants[0].id)
    }
  }, [sessions.restaurants, restaurantId])

  const totalAmount = useMemo(
    () => items.reduce((sum, i) => sum + Number(i.price || 0) * Number(i.quantity || 0), 0),
    [items],
  )

  const customerId = activeCustomer?.id
  const customerToken = activeCustomer?.token

  const loadOrders = useCallback(async () => {
    if (!customerToken) {
      setOrders([])
      return
    }
    try {
      const { data } = await apiFetch<OrderResponse[]>('/api/orders', { token: customerToken })
      setOrders(data)
    } catch (err) {
      pushApiError(err, 'Failed to load orders')
    }
  }, [customerToken, pushApiError])

  const loadSelected = useCallback(
    async (id: string) => {
      if (!customerToken) return
      try {
        const { data } = await apiFetch<OrderResponse>(`/api/orders/${id}`, { token: customerToken })
        if (selectedIdRef.current && selectedIdRef.current !== id) return
        setSelectedOrder(data)
        setLiveEtaSec(data.eta_seconds ?? null)
        if (data.rider_location) {
          setRiderPos({ lat: data.rider_location.lat, lng: data.rider_location.lng })
        }
      } catch (err) {
        pushApiError(err, 'Order lookup failed')
      }
    },
    [customerToken, pushApiError],
  )

  useEffect(() => {
    void loadOrders()
  }, [loadOrders])

  // Reset per-order UI state ONLY when the selected order ID or customer actually changes
  useEffect(() => {
    if (!paramOrderId || !customerId) return
    setChat([])
    setRiderPos(null)
    setLiveEtaSec(null)
    setLiveDistKm(null)
    setLastEventId(null)
    void loadSelected(paramOrderId)
  }, [paramOrderId, customerId, loadSelected])

  // Default to the most recent order when opening /track with no orderId
  useEffect(() => {
    if (!paramOrderId && orders[0]) {
      navigate(`/track/${orders[0].id}`, { replace: true })
    }
  }, [paramOrderId, orders, navigate])

  const handleSseEvent = useCallback((eventName: string, ev: TrackingEvent) => {
    if (ev.lat != null && ev.lng != null) {
      setRiderPos({ lat: ev.lat, lng: ev.lng })
    }
    if (ev.eta_seconds != null) {
      setLiveEtaSec(ev.eta_seconds)
    }
    if (ev.distance_remaining_km != null) {
      setLiveDistKm(ev.distance_remaining_km)
    }
    if (eventName === 'order.status' || eventName === 'order.assigned' || eventName === 'snapshot') {
      if (ev.order_id && customerId) {
        setSelectedOrder((prev) =>
          prev && prev.id === ev.order_id
            ? {
                ...prev,
                status: ev.status ?? prev.status,
                assigned_rider_id: ev.rider_id ?? prev.assigned_rider_id,
              }
            : prev,
        )
        if (eventName === 'order.status' || eventName === 'order.assigned') {
          void loadSelected(ev.order_id)
          void loadOrders()
        }
      }
    }
  }, [customerId, loadSelected, loadOrders])

  const trackPath = selectedOrder && !selectedOrder.status.match(/DELIVERED|CANCELLED/)
    ? `/api/orders/${selectedOrder.id}/track`
    : null
  const sseStatus = useSseStream(trackPath, activeCustomer?.token, handleSseEvent)

  // Leaflet live map for selected order
  useEffect(() => {
    if (!mapElRef.current || mapRef.current) return
    const map = L.map(mapElRef.current, { center: [12.9716, 77.5946], zoom: 13 })
    L.tileLayer(TILE_URL, { attribution: '&copy; OpenStreetMap contributors', maxZoom: 19 }).addTo(map)
    mapLayerRef.current = L.layerGroup().addTo(map)
    mapRef.current = map
    const resizeTimer = window.setTimeout(() => map.invalidateSize(), 150)
    const onResize = () => map.invalidateSize()
    window.addEventListener('resize', onResize)
    return () => {
      window.clearTimeout(resizeTimer)
      window.removeEventListener('resize', onResize)
      map.remove()
      mapRef.current = null
      mapLayerRef.current = null
    }
  }, [selectedOrder?.id])

  useEffect(() => {
    const group = mapLayerRef.current
    const map = mapRef.current
    if (!group || !map || !selectedOrder) return
    group.clearLayers()

    const pts: L.LatLngExpression[] = [
      [selectedOrder.pickup.lat, selectedOrder.pickup.lng],
      [selectedOrder.drop.lat, selectedOrder.drop.lng],
    ]

    L.polyline(pts, { color: '#94A3B8', weight: 2, dashArray: '5 5' }).addTo(group)

    const pickupIcon = L.divIcon({
      className: '',
      html: `<div style="width:22px;height:22px;border-radius:6px;background:#111317;color:#fff;font-size:10px;font-weight:700;display:flex;align-items:center;justify-content:center;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.2)">R</div>`,
      iconSize: [22, 22],
      iconAnchor: [11, 11],
    })
    L.marker([selectedOrder.pickup.lat, selectedOrder.pickup.lng], { icon: pickupIcon })
      .bindPopup('Pickup kitchen')
      .addTo(group)

    const dropIcon = L.divIcon({
      className: '',
      html: `<div style="width:20px;height:20px;border-radius:999px;background:#4F46E5;color:#fff;font-size:9px;font-weight:700;display:flex;align-items:center;justify-content:center;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.2)">D</div>`,
      iconSize: [20, 20],
      iconAnchor: [10, 10],
    })
    L.marker([selectedOrder.drop.lat, selectedOrder.drop.lng], { icon: dropIcon })
      .bindPopup('Drop location')
      .addTo(group)

    if (riderPos) {
      pts.push([riderPos.lat, riderPos.lng])
      L.polyline(
        [
          [riderPos.lat, riderPos.lng],
          [
            selectedOrder.status === 'PICKED_UP' ? selectedOrder.drop.lat : selectedOrder.pickup.lat,
            selectedOrder.status === 'PICKED_UP' ? selectedOrder.drop.lng : selectedOrder.pickup.lng,
          ],
        ],
        { color: '#DC2626', weight: 2.5 },
      ).addTo(group)
      const riderIcon = L.divIcon({
        className: '',
        html: `<div style="width:22px;height:22px;border-radius:999px;background:#DC2626;color:#fff;font-size:10px;font-weight:700;display:flex;align-items:center;justify-content:center;border:2.5px solid #fff;box-shadow:0 2px 8px rgba(220,38,38,0.45)">●</div>`,
        iconSize: [22, 22],
        iconAnchor: [11, 11],
      })
      L.marker([riderPos.lat, riderPos.lng], { icon: riderIcon }).bindPopup('Assigned rider (live)').addTo(group)
    }

    map.fitBounds(L.latLngBounds(pts).pad(0.28), { maxZoom: 15, animate: true })
  }, [selectedOrder, riderPos])

  const placeOrder = async (overrideTotal?: number, keepKey = false) => {
    if (!activeCustomer) return
    setBusy(true)
    const keyToUse = idemKey.trim() || `ord-${crypto.randomUUID().slice(0, 8)}`
    try {
      const payload =
        overrideTotal != null
          ? {
              restaurant_id: restaurantId,
              total: Number(overrideTotal.toFixed(2)),
              drop_lat: Number(dropLat),
              drop_lng: Number(dropLng),
            }
          : {
              restaurant_id: restaurantId,
              items: items.map((i) => ({ name: i.name, quantity: Number(i.quantity), price: Number(i.price) })),
              total: Number(totalAmount.toFixed(2)),
              drop_lat: Number(dropLat),
              drop_lng: Number(dropLng),
            }
      const { data, headers } = await apiFetch<OrderResponse>('/api/orders', {
        method: 'POST',
        token: activeCustomer.token,
        headers: { 'Idempotency-Key': keyToUse },
        body: JSON.stringify(payload),
      })
      const replayed = headers.get('Idempotency-Replayed') === 'true'
      pushToast({
        kind: replayed ? 'info' : 'success',
        title: replayed ? 'Idempotency replay returned saved order' : 'Order placed',
        detail: `${data.id} · ${formatMoney(data.total)}`,
      })
      if (!keepKey) {
        setIdemKey(`ord-${crypto.randomUUID().slice(0, 8)}`)
      }
      setSelectedOrder(data)
      setLiveEtaSec(data.eta_seconds ?? null)
      await loadOrders()
      navigate(`/track/${data.id}`)
    } catch (err) {
      pushApiError(err, 'Could not place order')
    } finally {
      setBusy(false)
    }
  }

  const sendWebhook = async (mode: 'valid' | 'forged' | 'replay') => {
    if (!selectedOrder) return
    setBusy(true)
    try {
      const eventId = mode === 'replay' && lastEventId ? lastEventId : `ui_evt_${crypto.randomUUID().slice(0, 12)}`
      const rawBody = JSON.stringify({
        id: eventId,
        type: 'payment.succeeded',
        data: { order_id: selectedOrder.id, amount: Number(selectedOrder.total) },
      })
      const sig =
        mode === 'forged'
          ? `t=${Math.floor(Date.now() / 1000)},v1=${'f'.repeat(64)}`
          : await signWebhookHmac(webhookSecret, rawBody)

      const { data } = await apiFetch<{ status: string; order_status?: string }>('/api/payments/webhook', {
        method: 'POST',
        headers: { 'X-Signature': sig },
        rawBody,
      })
      setLastEventId(eventId)
      pushToast({
        kind: data.status === 'already_processed' ? 'info' : 'success',
        title: data.status === 'already_processed' ? 'Webhook deduplicated (idempotent)' : 'Payment verified & accepted',
        detail: `event: ${eventId} → ${data.status}${data.order_status ? ` (${data.order_status})` : ''}`,
      })
      await loadSelected(selectedOrder.id)
      await loadOrders()
    } catch (err) {
      pushApiError(err, 'Webhook rejected')
    } finally {
      setBusy(false)
    }
  }

  const cancelOrder = async () => {
    if (!selectedOrder || !activeCustomer) return
    setBusy(true)
    try {
      const { data } = await apiFetch<OrderResponse>(`/api/orders/${selectedOrder.id}/status`, {
        method: 'POST',
        token: activeCustomer.token,
        body: JSON.stringify({ status: 'CANCELLED' }),
      })
      setSelectedOrder(data)
      pushToast({ kind: 'info', title: 'Order cancelled', detail: data.id })
      await loadOrders()
    } catch (err) {
      pushApiError(err, 'Cannot cancel order')
    } finally {
      setBusy(false)
    }
  }

  const askSupport = async (e?: React.FormEvent, preset?: string) => {
    e?.preventDefault()
    if (!selectedOrder || !activeCustomer) return
    const q = (preset ?? question).trim()
    if (!q) return
    setChat((prev) => [...prev, { id: `u-${Date.now()}`, role: 'user', text: q }])
    setQuestion('')
    setChatBusy(true)
    try {
      const { data } = await apiFetch<SupportAskResponse>('/api/support/ask', {
        method: 'POST',
        token: activeCustomer.token,
        body: JSON.stringify({ order_id: selectedOrder.id, question: q }),
      })
      setChat((prev) => [...prev, { id: `a-${Date.now()}`, role: 'assistant', text: data.answer, meta: data }])
    } catch (err) {
      pushApiError(err, 'Support request failed')
    } finally {
      setChatBusy(false)
    }
  }

  if (!activeCustomer) {
    return (
      <div className="flex flex-1 items-center justify-center p-8">
        <div className="max-w-md w-full">
          <EmptyState
            icon={<Clock className="h-5 w-5" />}
            title="No customer session active"
            description="Click Quick Sandbox in the sidebar or provision actors right here to place orders, test idempotency & signed webhooks, and track live deliveries via SSE."
            action={
              <button
                onClick={() => void provisionSandbox().catch((e) => pushApiError(e))}
                className="rounded-lg bg-brand-500 px-4 py-2 text-xs font-semibold text-white hover:bg-brand-600 transition"
              >
                Provision Sandbox Actors
              </button>
            }
          />
        </div>
      </div>
    )
  }

  const currentStepIdx = selectedOrder ? STEP_ORDER.indexOf(selectedOrder.status) : -1

  return (
    <div className="flex h-full flex-col">
      <header className="flex h-14 shrink-0 items-center justify-between border-b border-slate-200 bg-white px-5">
        <div className="flex items-center gap-3">
          <h1 className="text-[15px] font-semibold tracking-tight text-slate-900">Orders &amp; Live Tracking</h1>
          <select
            value={activeCustomer.id}
            onChange={(e) => setActiveCustomerId(e.target.value)}
            className="rounded-md border border-slate-200 bg-slate-50 px-2.5 py-1 text-xs font-medium text-slate-700 outline-none"
          >
            {sessions.customers.map((c) => (
              <option key={c.id} value={c.id}>
                {c.label} ({c.id.slice(0, 8)})
              </option>
            ))}
          </select>
        </div>
        <button
          onClick={() => void loadOrders()}
          className="inline-flex items-center gap-1.5 rounded-md border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          Refresh
        </button>
      </header>

      <div className="flex min-h-0 flex-1">
        {/* Left Rail: Order Composer + History */}
        <aside className="flex w-[340px] shrink-0 flex-col border-r border-slate-200 bg-white overflow-y-auto">
          <div className="border-b border-slate-200 p-4">
            <h2 className="text-xs font-semibold uppercase tracking-wider text-slate-500">New Order</h2>

            <div className="mt-3 space-y-2.5">
              <div>
                <label className="mb-1 block text-[11px] font-medium text-slate-600">Restaurant</label>
                <select
                  value={restaurantId}
                  onChange={(e) => setRestaurantId(e.target.value)}
                  className="w-full rounded-md border border-slate-200 bg-white px-2.5 py-1.5 text-xs outline-none focus:border-slate-400"
                >
                  {sessions.restaurants.map((r) => (
                    <option key={r.id} value={r.id}>
                      {r.label} ({r.id.slice(0, 10)})
                    </option>
                  ))}
                  {sessions.restaurants.length === 0 && <option value="">Provision sandbox first</option>}
                </select>
              </div>

              <div className="space-y-1.5">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium text-slate-600">Items</span>
                  <button
                    type="button"
                    onClick={() => setItems((p) => [...p, { name: 'Masala Chai', quantity: 1, price: 60 }])}
                    className="inline-flex items-center gap-0.5 text-[11px] font-medium text-brand-600 hover:underline"
                  >
                    <Plus className="h-3 w-3" /> Add
                  </button>
                </div>
                {items.map((item, idx) => (
                  <div key={idx} className="grid grid-cols-[1fr_44px_62px_20px] gap-1 items-center">
                    <input
                      value={item.name}
                      onChange={(e) =>
                        setItems((p) => p.map((it, i) => (i === idx ? { ...it, name: e.target.value } : it)))
                      }
                      className="rounded border border-slate-200 px-2 py-1 text-[11px] outline-none"
                    />
                    <input
                      type="number"
                      min={1}
                      value={item.quantity}
                      onChange={(e) =>
                        setItems((p) => p.map((it, i) => (i === idx ? { ...it, quantity: Number(e.target.value) } : it)))
                      }
                      className="rounded border border-slate-200 px-1.5 py-1 text-[11px] tabular-nums outline-none"
                    />
                    <input
                      type="number"
                      min={1}
                      step="0.01"
                      value={item.price}
                      onChange={(e) =>
                        setItems((p) => p.map((it, i) => (i === idx ? { ...it, price: Number(e.target.value) } : it)))
                      }
                      className="rounded border border-slate-200 px-1.5 py-1 text-[11px] tabular-nums outline-none"
                    />
                    <button
                      type="button"
                      disabled={items.length <= 1}
                      onClick={() => setItems((p) => p.filter((_, i) => i !== idx))}
                      className="text-slate-400 hover:text-rose-600 disabled:opacity-30"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                ))}
              </div>

              <div className="grid grid-cols-2 gap-2">
                <div>
                  <label className="mb-1 block text-[11px] font-medium text-slate-600">Drop Lat</label>
                  <input
                    value={dropLat}
                    onChange={(e) => setDropLat(e.target.value)}
                    className="w-full rounded-md border border-slate-200 px-2 py-1 font-mono text-[11px] outline-none"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11px] font-medium text-slate-600">Drop Lng</label>
                  <input
                    value={dropLng}
                    onChange={(e) => setDropLng(e.target.value)}
                    className="w-full rounded-md border border-slate-200 px-2 py-1 font-mono text-[11px] outline-none"
                  />
                </div>
              </div>

              <div>
                <label className="mb-1 block text-[11px] font-medium text-slate-600">Idempotency-Key</label>
                <input
                  value={idemKey}
                  onChange={(e) => setIdemKey(e.target.value)}
                  className="w-full rounded-md border border-slate-200 bg-slate-50 px-2 py-1 font-mono text-[11px] outline-none focus:border-slate-400"
                />
              </div>

              <div className="flex items-center justify-between pt-1 text-xs">
                <span className="text-slate-500">Total</span>
                <span className="font-semibold tabular-nums text-slate-900">{formatMoney(totalAmount)}</span>
              </div>

              <button
                disabled={busy || !restaurantId}
                onClick={() => void placeOrder()}
                className="flex w-full items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-3 py-2 text-xs font-semibold text-white hover:bg-slate-800 disabled:opacity-50"
              >
                {busy && <Spinner className="h-3.5 w-3.5" />}
                Place Order
              </button>

              <div className="grid grid-cols-2 gap-1.5">
                <button
                  type="button"
                  disabled={busy || !restaurantId}
                  onClick={() => void placeOrder(undefined, true)}
                  className="rounded-md border border-slate-200 px-2 py-1 text-[10px] font-medium text-slate-600 hover:bg-slate-50"
                  title="Send again keeping the exact same Idempotency-Key"
                >
                  Replay same key
                </button>
                <button
                  type="button"
                  disabled={busy || !restaurantId}
                  onClick={() => void placeOrder(totalAmount + 99, true)}
                  className="rounded-md border border-slate-200 px-2 py-1 text-[10px] font-medium text-slate-600 hover:bg-slate-50"
                  title="Test 422 IDEMPOTENCY_KEY_REUSED"
                >
                  Test key reuse (422)
                </button>
              </div>
            </div>
          </div>

          {/* Order History List */}
          <div className="p-3">
            <h2 className="mb-2 px-1 text-[11px] font-semibold uppercase tracking-wider text-slate-500">
              Your Orders ({orders.length})
            </h2>
            {orders.length === 0 ? (
              <p className="px-1 text-xs text-slate-400">Orders you place appear here.</p>
            ) : (
              <div className="space-y-1">
                {orders.map((o) => {
                  const active = selectedOrder?.id === o.id
                  return (
                    <button
                      key={o.id}
                      onClick={() => navigate(`/track/${o.id}`)}
                      className={`w-full rounded-lg border p-2.5 text-left transition ${
                        active
                          ? 'border-slate-300 bg-slate-50 shadow-card'
                          : 'border-transparent hover:border-slate-200 hover:bg-slate-50/70'
                      }`}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-mono text-[11px] text-slate-700 truncate">{o.id.slice(0, 14)}…</span>
                        <StatusBadge status={o.status} />
                      </div>
                      <div className="mt-1 flex items-center justify-between text-[11px] text-slate-500 tabular-nums">
                        <span>{formatMoney(o.total)}</span>
                        <span>{formatTime(o.created_at)}</span>
                      </div>
                    </button>
                  )
                })}
              </div>
            )}
          </div>
        </aside>

        {/* Right Detail Workspace */}
        <section className="flex min-w-0 flex-1 flex-col overflow-y-auto p-5 space-y-4">
          {!selectedOrder ? (
            <EmptyState
              icon={<Clock className="h-5 w-5" />}
              title="Select or place an order"
              description="Place a new order on the left to test Idempotency-Key safety, signed payment webhooks, live SSE tracking, and grounded AI support."
            />
          ) : (
            <>
              {/* Header Card */}
              <div className="rounded-xl border border-slate-200 bg-white p-4 shadow-card">
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <div>
                    <div className="flex items-center gap-2.5">
                      <CopyId id={selectedOrder.id} className="text-[13px] font-semibold text-slate-900" />
                      <StatusBadge status={selectedOrder.status} />
                      <PaymentBadge status={selectedOrder.payment_status} />
                      {trackPath && (
                        <span
                          className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[10px] font-medium ${
                            sseStatus === 'open'
                              ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
                              : 'border-slate-200 bg-slate-50 text-slate-500'
                          }`}
                        >
                          <span className={`h-1.5 w-1.5 rounded-full ${sseStatus === 'open' ? 'bg-emerald-500 animate-pulse' : 'bg-slate-400'}`} />
                          {sseStatus === 'open' ? 'SSE Live' : 'Syncing'}
                        </span>
                      )}
                    </div>
                    <div className="mt-1 text-xs text-slate-500 tabular-nums">
                      Total <strong className="text-slate-900">{formatMoney(selectedOrder.total)}</strong>
                      {selectedOrder.assigned_rider_id && (
                        <> · Rider <code className="font-mono text-slate-700">{selectedOrder.assigned_rider_id}</code></>
                      )}
                    </div>
                  </div>
                  <div className="flex items-center gap-3">
                    <div className="text-right">
                      <div className="text-[10px] font-semibold uppercase tracking-wider text-slate-400">Live ETA</div>
                      <div className="text-lg font-semibold tabular-nums text-slate-900">
                        {selectedOrder.status === 'DELIVERED' ? 'Delivered' : formatEta(liveEtaSec ?? selectedOrder.eta_seconds)}
                      </div>
                      {liveDistKm != null && selectedOrder.status !== 'DELIVERED' && (
                        <div className="text-[10px] tabular-nums text-slate-400">{liveDistKm} km left</div>
                      )}
                    </div>
                    {(selectedOrder.status === 'PLACED' || selectedOrder.status === 'ACCEPTED') && (
                      <button
                        onClick={() => void cancelOrder()}
                        disabled={busy}
                        className="inline-flex items-center gap-1 rounded-md border border-rose-200 bg-rose-50 px-2.5 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-100"
                      >
                        <Ban className="h-3.5 w-3.5" />
                        Cancel
                      </button>
                    )}
                  </div>
                </div>

                {/* 5-step horizontal stepper */}
                {selectedOrder.status !== 'CANCELLED' && (
                  <div className="mt-5 grid grid-cols-5 gap-2">
                    {STEP_ORDER.map((step, i) => {
                      const done = currentStepIdx >= i
                      const current = currentStepIdx === i
                      const ts =
                        step === 'PLACED' ? selectedOrder.placed_at :
                        step === 'ACCEPTED' ? selectedOrder.accepted_at :
                        step === 'READY' ? selectedOrder.ready_at :
                        step === 'PICKED_UP' ? selectedOrder.picked_up_at :
                        selectedOrder.delivered_at
                      return (
                        <div key={step} className="min-w-0">
                          <div className="flex items-center gap-1.5">
                            <div
                              className={`h-1.5 flex-1 rounded-full ${
                                done ? (current ? 'bg-brand-500' : 'bg-slate-900') : 'bg-slate-200'
                              }`}
                            />
                          </div>
                          <div className="mt-1.5 flex items-center gap-1 text-[11px] font-medium text-slate-700">
                            {done && <CheckCircle2 className={`h-3 w-3 shrink-0 ${current ? 'text-brand-500' : 'text-slate-900'}`} />}
                            <span className="truncate">{step === 'PICKED_UP' ? 'In transit' : step.charAt(0) + step.slice(1).toLowerCase()}</span>
                          </div>
                          <div className="font-mono text-[10px] text-slate-400 tabular-nums">{formatTime(ts)}</div>
                        </div>
                      )
                    })}
                  </div>
                )}
              </div>

              {/* Payment Webhook Sandbox Card (visible when PLACED) */}
              {selectedOrder.status === 'PLACED' && selectedOrder.payment_status === 'PENDING' && (
                <div className="rounded-xl border border-amber-200 bg-amber-50/60 p-4">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <CreditCard className="h-4 w-4 text-amber-700" />
                      <span className="text-xs font-semibold text-amber-900">Payment Webhook Sandbox (HMAC-SHA256)</span>
                    </div>
                    <input
                      value={webhookSecret}
                      onChange={(e) => setWebhookSecret(e.target.value)}
                      aria-label="Webhook secret"
                      className="rounded-md border border-amber-300 bg-white px-2 py-1 font-mono text-[11px] text-slate-700 outline-none w-48"
                    />
                  </div>
                  <p className="mt-1 text-[11px] text-amber-800">
                    Signs the exact raw JSON body in your browser with Web Crypto and posts to <code className="font-mono">POST /api/payments/webhook</code>.
                  </p>
                  <div className="mt-3 flex flex-wrap gap-2">
                    <button
                      disabled={busy}
                      onClick={() => void sendWebhook('valid')}
                      className="rounded-md bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
                    >
                      Pay (Valid Signature)
                    </button>
                    <button
                      disabled={busy}
                      onClick={() => void sendWebhook('forged')}
                      className="inline-flex items-center gap-1 rounded-md border border-rose-200 bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-50"
                    >
                      <ShieldAlert className="h-3.5 w-3.5" />
                      Send Forged (401)
                    </button>
                    {lastEventId && (
                      <button
                        disabled={busy}
                        onClick={() => void sendWebhook('replay')}
                        className="rounded-md border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                      >
                        Replay Same Event ID
                      </button>
                    )}
                  </div>
                </div>
              )}

              {/* Split: Live Map + Grounded AI Support */}
              <div className="grid flex-1 min-h-[360px] grid-cols-1 gap-4 xl:grid-cols-[1.25fr_1fr]">
                <div className="flex flex-col overflow-hidden rounded-xl border border-slate-200 bg-white shadow-card">
                  <div className="flex items-center justify-between border-b border-slate-100 px-4 py-2.5 text-xs">
                    <span className="font-semibold text-slate-800">Live Route Map</span>
                    <span className="text-[11px] text-slate-400">
                      {riderPos
                        ? `Rider @ ${riderPos.lat.toFixed(4)}, ${riderPos.lng.toFixed(4)}`
                        : selectedOrder.assigned_rider_id
                          ? 'Waiting for rider GPS ping…'
                          : 'No rider assigned yet'}
                    </span>
                  </div>
                  <div ref={mapElRef} className="min-h-[300px] flex-1" />
                </div>

                {/* Grounded AI Support Chat */}
                <div className="flex flex-col overflow-hidden rounded-xl border border-slate-200 bg-white shadow-card">
                  <div className="flex items-center justify-between border-b border-slate-100 px-4 py-2.5">
                    <div className="flex items-center gap-2 text-xs font-semibold text-slate-800">
                      <Sparkles className="h-3.5 w-3.5 text-brand-500" />
                      Grounded AI Support
                    </div>
                    <span className="text-[10px] font-medium text-slate-400">Read-only tool calls</span>
                  </div>

                  <div className="flex gap-1.5 border-b border-slate-100 bg-slate-50/70 px-3 py-2">
                    {['Where is my order?', 'Why is it late?'].map((preset) => (
                      <button
                        key={preset}
                        disabled={chatBusy}
                        onClick={() => void askSupport(undefined, preset)}
                        className="rounded-md border border-slate-200 bg-white px-2.5 py-1 text-[11px] font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                      >
                        {preset}
                      </button>
                    ))}
                  </div>

                  <div className="flex-1 space-y-3 overflow-y-auto p-3.5">
                    {chat.length === 0 && (
                      <p className="py-8 text-center text-xs text-slate-400">
                        Ask about status, ETA, or delays. Answers come strictly from verified DB &amp; Redis tool calls.
                      </p>
                    )}
                    {chat.map((msg) => (
                      <div key={msg.id} className={msg.role === 'user' ? 'flex justify-end' : 'flex justify-start'}>
                        <div
                          className={`max-w-[92%] rounded-lg px-3 py-2 text-xs leading-relaxed ${
                            msg.role === 'user'
                              ? 'bg-slate-900 text-white'
                              : 'border border-slate-200 bg-slate-50 text-slate-800'
                          }`}
                        >
                          <p>{msg.text}</p>
                          {msg.meta && (
                            <div className="mt-2 border-t border-slate-200/80 pt-2 space-y-1.5">
                              <div className="flex items-center gap-1.5 flex-wrap">
                                {msg.meta.delay_reason && (
                                  <DelayBadge reason={msg.meta.delay_reason} severity={msg.meta.severity} />
                                )}
                                <span className="rounded bg-white border border-slate-200 px-1.5 py-0.5 font-mono text-[9px] text-slate-500">
                                  {msg.meta.mode}
                                </span>
                              </div>
                              <button
                                type="button"
                                onClick={() => setExpandedFactId((id) => (id === msg.id ? null : msg.id))}
                                className="inline-flex items-center gap-1 font-mono text-[10px] text-slate-500 hover:text-slate-800"
                              >
                                {expandedFactId === msg.id ? <ChevronDown className="h-3 w-3" /> : <ChevronRight className="h-3 w-3" />}
                                Tools: {msg.meta.tool_calls_used.join(', ')}
                              </button>
                              {expandedFactId === msg.id && (
                                <pre className="max-h-36 overflow-auto rounded border border-slate-200 bg-white p-2 font-mono text-[10px] text-slate-600">
                                  {JSON.stringify(msg.meta.facts, null, 2)}
                                </pre>
                              )}
                            </div>
                          )}
                        </div>
                      </div>
                    ))}
                    {chatBusy && (
                      <div className="inline-flex items-center gap-2 text-xs text-slate-400">
                        <Spinner className="h-3.5 w-3.5" /> Inspecting live order tools…
                      </div>
                    )}
                  </div>

                  <form onSubmit={askSupport} className="flex items-center gap-2 border-t border-slate-100 p-2.5">
                    <input
                      value={question}
                      onChange={(e) => setQuestion(e.target.value)}
                      placeholder="Ask about this order…"
                      className="flex-1 rounded-md border border-slate-200 px-2.5 py-1.5 text-xs outline-none focus:border-slate-400"
                    />
                    <button
                      type="submit"
                      disabled={chatBusy || !question.trim()}
                      className="inline-flex h-8 w-8 items-center justify-center rounded-md bg-brand-500 text-white hover:bg-brand-600 disabled:opacity-50"
                    >
                      <Send className="h-3.5 w-3.5" />
                    </button>
                  </form>
                </div>
              </div>
            </>
          )}
        </section>
      </div>
    </div>
  )
}
