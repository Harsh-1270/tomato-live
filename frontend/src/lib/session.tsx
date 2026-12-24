import React, { createContext, useCallback, useContext, useEffect, useState } from 'react'
import { apiFetch, ApiError } from './api'
import type { EvalActorsResponse, Role } from '../types/api'

export interface ActorSession {
  id: string
  token: string
  label: string
  role: Role
  capacity?: number
}

export interface SessionState {
  admin: ActorSession | null
  customers: ActorSession[]
  restaurants: ActorSession[]
  riders: ActorSession[]
  activeCustomerId: string | null
  activeRestaurantId: string | null
  activeRiderId: string | null
}

export interface ToastMessage {
  id: string
  kind: 'success' | 'error' | 'info' | 'warn'
  title: string
  detail?: string
  code?: string
  traceId?: string
}

const STORAGE_KEY = 'tomato_live_sessions_v1'

const EMPTY_STATE: SessionState = {
  admin: null,
  customers: [],
  restaurants: [],
  riders: [],
  activeCustomerId: null,
  activeRestaurantId: null,
  activeRiderId: null,
}

function loadState(): SessionState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return EMPTY_STATE
    return { ...EMPTY_STATE, ...(JSON.parse(raw) as Partial<SessionState>) }
  } catch {
    return EMPTY_STATE
  }
}

interface SessionContextValue {
  sessions: SessionState
  activeCustomer: ActorSession | null
  activeRestaurant: ActorSession | null
  activeRider: ActorSession | null
  setActiveCustomerId: (id: string) => void
  setActiveRestaurantId: (id: string) => void
  setActiveRiderId: (id: string) => void
  addActor: (actor: ActorSession) => void
  clearSessions: () => void
  provisionSandbox: () => Promise<EvalActorsResponse>
  toasts: ToastMessage[]
  pushToast: (msg: Omit<ToastMessage, 'id'>) => void
  pushApiError: (err: unknown, fallback?: string) => void
  dismissToast: (id: string) => void
}

const SessionContext = createContext<SessionContextValue | null>(null)

export function SessionProvider({ children }: { children: React.ReactNode }) {
  const [sessions, setSessions] = useState<SessionState>(loadState)
  const [toasts, setToasts] = useState<ToastMessage[]>([])

  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(sessions))
    } catch {
      // Ignore storage quota errors
    }
  }, [sessions])

  const dismissToast = useCallback((id: string) => {
    setToasts((prev) => prev.filter((t) => t.id !== id))
  }, [])

  const pushToast = useCallback((msg: Omit<ToastMessage, 'id'>) => {
    const id = `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`
    setToasts((prev) => [{ ...msg, id }, ...prev].slice(0, 4))
    setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id))
    }, 5000)
  }, [])

  const pushApiError = useCallback(
    (err: unknown, fallback = 'Request failed') => {
      if (err instanceof ApiError) {
        pushToast({
          kind: 'error',
          title: err.message,
          code: err.code,
          traceId: err.traceId,
        })
      } else if (err instanceof Error) {
        pushToast({ kind: 'error', title: err.message || fallback })
      } else {
        pushToast({ kind: 'error', title: fallback })
      }
    },
    [pushToast],
  )

  const addActor = useCallback((actor: ActorSession) => {
    setSessions((prev) => {
      if (actor.role === 'ADMIN') {
        return { ...prev, admin: actor }
      }
      if (actor.role === 'CUSTOMER') {
        const list = [actor, ...prev.customers.filter((a) => a.id !== actor.id)]
        return { ...prev, customers: list, activeCustomerId: actor.id }
      }
      if (actor.role === 'RESTAURANT') {
        const list = [actor, ...prev.restaurants.filter((a) => a.id !== actor.id)]
        return { ...prev, restaurants: list, activeRestaurantId: actor.id }
      }
      const list = [actor, ...prev.riders.filter((a) => a.id !== actor.id)]
      return { ...prev, riders: list, activeRiderId: actor.id }
    })
  }, [])

  const provisionSandbox = useCallback(async () => {
    const { data } = await apiFetch<EvalActorsResponse>('/api/eval/actors', {
      method: 'POST',
      body: JSON.stringify({
        riders: 3,
        restaurants: 2,
        customers: 2,
        near: { lat: 12.9716, lng: 77.5946 },
        rider_capacity: 2,
      }),
    })

    setSessions((prev) => {
      const newCust: ActorSession[] = data.customers.map((c, i) => ({
        id: c.id,
        token: c.token,
        label: `Customer ${prev.customers.length + i + 1}`,
        role: 'CUSTOMER',
      }))
      const newRest: ActorSession[] = data.restaurants.map((r, i) => ({
        id: r.id,
        token: r.token,
        label: `Kitchen ${prev.restaurants.length + i + 1}`,
        role: 'RESTAURANT',
      }))
      const newRiders: ActorSession[] = data.riders.map((r, i) => ({
        id: r.id,
        token: r.token,
        label: `Rider ${prev.riders.length + i + 1}`,
        role: 'RIDER',
        capacity: r.capacity,
      }))
      return {
        ...prev,
        customers: [...newCust, ...prev.customers].slice(0, 10),
        restaurants: [...newRest, ...prev.restaurants].slice(0, 10),
        riders: [...newRiders, ...prev.riders].slice(0, 12),
        activeCustomerId: newCust[0]?.id ?? prev.activeCustomerId,
        activeRestaurantId: newRest[0]?.id ?? prev.activeRestaurantId,
        activeRiderId: newRiders[0]?.id ?? prev.activeRiderId,
      }
    })

    pushToast({
      kind: 'success',
      title: 'Sandbox actors provisioned',
      detail: 'Created 2 kitchens, 2 customers, and 3 riders near Bengaluru (12.9716, 77.5946).',
    })
    return data
  }, [pushToast])

  const clearSessions = useCallback(() => {
    setSessions(EMPTY_STATE)
    pushToast({ kind: 'info', title: 'Local sessions cleared' })
  }, [pushToast])

  const activeCustomer = sessions.customers.find((c) => c.id === sessions.activeCustomerId) ?? sessions.customers[0] ?? null
  const activeRestaurant = sessions.restaurants.find((r) => r.id === sessions.activeRestaurantId) ?? sessions.restaurants[0] ?? null
  const activeRider = sessions.riders.find((r) => r.id === sessions.activeRiderId) ?? sessions.riders[0] ?? null

  return (
    <SessionContext.Provider
      value={{
        sessions,
        activeCustomer,
        activeRestaurant,
        activeRider,
        setActiveCustomerId: (id) => setSessions((p) => ({ ...p, activeCustomerId: id })),
        setActiveRestaurantId: (id) => setSessions((p) => ({ ...p, activeRestaurantId: id })),
        setActiveRiderId: (id) => setSessions((p) => ({ ...p, activeRiderId: id })),
        addActor,
        clearSessions,
        provisionSandbox,
        toasts,
        pushToast,
        pushApiError,
        dismissToast,
      }}
    >
      {children}
    </SessionContext.Provider>
  )
}

export function useSession() {
  const ctx = useContext(SessionContext)
  if (!ctx) throw new Error('useSession must be used inside SessionProvider')
  return ctx
}
