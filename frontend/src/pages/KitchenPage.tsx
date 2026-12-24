import { useCallback, useEffect, useState } from 'react'
import { ArrowRight, Ban, RefreshCw, UtensilsCrossed } from 'lucide-react'
import { apiFetch } from '../lib/api'
import { formatElapsed, formatMoney } from '../lib/format'
import { useSession } from '../lib/session'
import type { OrderResponse, OrderStatus } from '../types/api'
import { CopyId, EmptyState, PaymentBadge, Spinner } from '../components/ui'

const LANES: Array<{ status: OrderStatus; title: string; accent: string }> = [
  { status: 'PLACED', title: 'Awaiting Payment', accent: 'bg-slate-400' },
  { status: 'ACCEPTED', title: 'Preparing', accent: 'bg-sky-500' },
  { status: 'READY', title: 'Ready / Dispatching', accent: 'bg-amber-500' },
  { status: 'PICKED_UP', title: 'Out for Delivery', accent: 'bg-indigo-500' },
  { status: 'DELIVERED', title: 'Delivered', accent: 'bg-emerald-500' },
]

export function KitchenPage() {
  const {
    sessions,
    activeRestaurant,
    setActiveRestaurantId,
    provisionSandbox,
    pushToast,
    pushApiError,
  } = useSession()

  const [orders, setOrders] = useState<OrderResponse[]>([])
  const [busyOrderId, setBusyOrderId] = useState<string | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [, setTick] = useState(0)

  const loadOrders = useCallback(async () => {
    if (!activeRestaurant) return
    setRefreshing(true)
    try {
      const { data } = await apiFetch<OrderResponse[]>('/api/orders', { token: activeRestaurant.token })
      setOrders(data)
    } catch (err) {
      pushApiError(err, 'Failed to load kitchen queue')
    } finally {
      setRefreshing(false)
    }
  }, [activeRestaurant, pushApiError])

  useEffect(() => {
    void loadOrders()
    if (!activeRestaurant) return
    const poll = window.setInterval(() => void loadOrders(), 4000)
    const clock = window.setInterval(() => setTick((t) => t + 1), 1000)
    return () => {
      window.clearInterval(poll)
      window.clearInterval(clock)
    }
  }, [activeRestaurant, loadOrders])

  const updateStatus = async (orderId: string, status: OrderStatus) => {
    if (!activeRestaurant) return
    setBusyOrderId(orderId)
    try {
      await apiFetch<OrderResponse>(`/api/orders/${orderId}/status`, {
        method: 'POST',
        token: activeRestaurant.token,
        body: JSON.stringify({ status }),
      })
      pushToast({
        kind: 'success',
        title: status === 'READY' ? 'Marked READY — async dispatch queued' : `Order moved to ${status}`,
        detail: orderId,
      })
      await loadOrders()
    } catch (err) {
      pushApiError(err, 'Status update rejected')
    } finally {
      setBusyOrderId(null)
    }
  }

  if (!activeRestaurant) {
    return (
      <div className="flex flex-1 items-center justify-center p-8">
        <div className="max-w-md w-full">
          <EmptyState
            icon={<UtensilsCrossed className="h-5 w-5" />}
            title="No restaurant session active"
            description="Provision sandbox actors or register a Restaurant account to manage incoming tickets and trigger asynchronous rider dispatch."
            action={
              <button
                onClick={() => void provisionSandbox().catch((e) => pushApiError(e))}
                className="rounded-lg bg-brand-500 px-4 py-2 text-xs font-semibold text-white hover:bg-brand-600"
              >
                Provision Sandbox Actors
              </button>
            }
          />
        </div>
      </div>
    )
  }

  return (
    <div className="flex h-full flex-col">
      <header className="flex h-14 shrink-0 items-center justify-between border-b border-slate-200 bg-white px-5">
        <div className="flex items-center gap-3">
          <h1 className="text-[15px] font-semibold tracking-tight text-slate-900">Kitchen Board</h1>
          <select
            value={activeRestaurant.id}
            onChange={(e) => setActiveRestaurantId(e.target.value)}
            className="rounded-md border border-slate-200 bg-slate-50 px-2.5 py-1 text-xs font-medium text-slate-700 outline-none"
          >
            {sessions.restaurants.map((r) => (
              <option key={r.id} value={r.id}>
                {r.label} ({r.id.slice(0, 10)})
              </option>
            ))}
          </select>
          <span className="text-[11px] text-slate-400 tabular-nums">{orders.length} ticket(s)</span>
        </div>

        <button
          onClick={() => void loadOrders()}
          className="inline-flex items-center gap-1.5 rounded-md border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
        >
          {refreshing ? <Spinner className="h-3.5 w-3.5" /> : <RefreshCw className="h-3.5 w-3.5" />}
          Refresh
        </button>
      </header>

      <div className="flex-1 overflow-x-auto p-4">
        <div className="grid h-full min-w-[1040px] grid-cols-5 gap-3.5">
          {LANES.map((lane) => {
            const laneOrders = orders.filter((o) => o.status === lane.status)
            return (
              <div key={lane.status} className="flex min-h-0 flex-col rounded-xl border border-slate-200 bg-slate-100/70">
                <div className="flex items-center justify-between border-b border-slate-200/80 px-3 py-2.5">
                  <div className="flex items-center gap-2">
                    <span className={`h-2 w-2 rounded-full ${lane.accent}`} />
                    <span className="text-xs font-semibold text-slate-800">{lane.title}</span>
                  </div>
                  <span className="rounded bg-white px-1.5 py-0.5 text-[10px] font-semibold tabular-nums text-slate-500 border border-slate-200">
                    {laneOrders.length}
                  </span>
                </div>

                <div className="flex-1 space-y-2.5 overflow-y-auto p-2.5">
                  {laneOrders.length === 0 ? (
                    <div className="rounded-lg border border-dashed border-slate-200 px-3 py-6 text-center text-[11px] text-slate-400">
                      No tickets
                    </div>
                  ) : (
                    laneOrders.map((order) => {
                      const anchor = order.accepted_at ?? order.placed_at
                      const ageMin = Math.floor((Date.now() - new Date(anchor).getTime()) / 60000)
                      const slaWarn = order.status === 'ACCEPTED' && ageMin >= order.prep_time_minutes
                      const slaCrit = order.status === 'ACCEPTED' && ageMin >= order.prep_time_minutes + 5
                      const busy = busyOrderId === order.id

                      return (
                        <div
                          key={order.id}
                          className="rounded-lg border border-slate-200 bg-white p-3 shadow-card space-y-2.5"
                        >
                          <div className="flex items-center justify-between gap-2">
                            <CopyId id={order.id} />
                            <PaymentBadge status={order.payment_status} />
                          </div>

                          {order.items.length > 0 ? (
                            <ul className="space-y-0.5 text-[11px] text-slate-700">
                              {order.items.map((it, i) => (
                                <li key={i} className="flex justify-between gap-2">
                                  <span className="truncate">{it.quantity}× {it.name}</span>
                                </li>
                              ))}
                            </ul>
                          ) : (
                            <p className="text-[11px] text-slate-400">Order total only</p>
                          )}

                          <div className="flex items-center justify-between text-[11px] tabular-nums">
                            <span className="font-semibold text-slate-900">{formatMoney(order.total)}</span>
                            <span
                              className={`font-mono text-[10px] font-medium ${
                                slaCrit ? 'text-rose-600' : slaWarn ? 'text-amber-700' : 'text-slate-400'
                              }`}
                            >
                              {formatElapsed(anchor)}
                            </span>
                          </div>

                          {order.assigned_rider_id && (
                            <div className="rounded bg-slate-50 border border-slate-200 px-2 py-1 font-mono text-[10px] text-slate-600">
                              Rider: {order.assigned_rider_id.slice(0, 14)}
                            </div>
                          )}

                          {order.status === 'ACCEPTED' && (
                            <button
                              disabled={busy}
                              onClick={() => void updateStatus(order.id, 'READY')}
                              className="flex w-full items-center justify-center gap-1.5 rounded-md bg-slate-900 px-2.5 py-1.5 text-[11px] font-semibold text-white hover:bg-slate-800 disabled:opacity-50"
                            >
                              {busy ? <Spinner className="h-3 w-3" /> : <ArrowRight className="h-3 w-3" />}
                              Mark Ready → Dispatch
                            </button>
                          )}

                          {(order.status === 'PLACED' || order.status === 'ACCEPTED' || order.status === 'READY') && (
                            <button
                              disabled={busy}
                              onClick={() => void updateStatus(order.id, 'CANCELLED')}
                              className="flex w-full items-center justify-center gap-1 rounded-md border border-slate-200 px-2 py-1 text-[10px] font-medium text-slate-500 hover:border-rose-200 hover:bg-rose-50 hover:text-rose-700 disabled:opacity-50"
                            >
                              <Ban className="h-3 w-3" />
                              Cancel Ticket
                            </button>
                          )}
                        </div>
                      )
                    })
                  )}
                </div>
              </div>
            )
          })}
        </div>
      </div>
    </div>
  )
}
