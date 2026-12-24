import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react'
import { apiFetch } from './api'
import { type ActorSession, useSession } from './session'
import type { Coords, PingResponse } from '../types/api'

export interface AutoDriveTarget {
  orderId: string
  lat: number
  lng: number
  label: 'pickup' | 'drop'
}

export interface RiderTelemetryState {
  online: boolean
  coords: Coords
  speedKmh: number
  lastPingAt: string | null
  autoDriveTarget: AutoDriveTarget | null
}

const DEFAULT_COORDS: Coords = { lat: 12.9718, lng: 77.5948 }
const DEFAULT_SPEED_KMH = 24
const PING_INTERVAL_MS = 5000
const COORDS_STORAGE_KEY = 'tomato_live_rider_coords_v1'

export function haversineKm(a: Coords, b: Coords): number {
  const toRad = (deg: number) => (deg * Math.PI) / 180
  const dLat = toRad(b.lat - a.lat)
  const dLng = toRad(b.lng - a.lng)
  const lat1 = toRad(a.lat)
  const lat2 = toRad(b.lat)
  const h =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2) * Math.sin(dLng / 2)
  return 6371 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h))
}

function advanceToward(from: Coords, to: Coords, stepKm: number): { next: Coords; arrived: boolean } {
  const distKm = haversineKm(from, to)
  if (distKm <= 0.02 || distKm <= stepKm) {
    return { next: { lat: Number(to.lat.toFixed(6)), lng: Number(to.lng.toFixed(6)) }, arrived: true }
  }
  const ratio = stepKm / distKm
  return {
    next: {
      lat: Number((from.lat + (to.lat - from.lat) * ratio).toFixed(6)),
      lng: Number((from.lng + (to.lng - from.lng) * ratio).toFixed(6)),
    },
    arrived: false,
  }
}

function bearingDeg(from: Coords, to: Coords): number {
  const toRad = (d: number) => (d * Math.PI) / 180
  const dLng = toRad(to.lng - from.lng)
  const y = Math.sin(dLng) * Math.cos(toRad(to.lat))
  const x =
    Math.cos(toRad(from.lat)) * Math.sin(toRad(to.lat)) -
    Math.sin(toRad(from.lat)) * Math.cos(toRad(to.lat)) * Math.cos(dLng)
  return Math.round((((Math.atan2(y, x) * 180) / Math.PI) + 360) % 360)
}

function loadSavedCoords(): Record<string, Coords> {
  try {
    const raw = localStorage.getItem(COORDS_STORAGE_KEY)
    return raw ? (JSON.parse(raw) as Record<string, Coords>) : {}
  } catch {
    return {}
  }
}

function defaultState(coords?: Coords): RiderTelemetryState {
  return {
    online: false,
    coords: coords ?? { ...DEFAULT_COORDS },
    speedKmh: DEFAULT_SPEED_KMH,
    lastPingAt: null,
    autoDriveTarget: null,
  }
}

interface RiderTelemetryContextValue {
  getState: (riderId: string | undefined) => RiderTelemetryState
  onlineCount: number
  setOnline: (rider: ActorSession, online: boolean) => void
  setCoords: (riderId: string, coords: Coords) => void
  setSpeedKmh: (riderId: string, speedKmh: number) => void
  setAutoDriveTarget: (riderId: string, target: AutoDriveTarget | null) => void
  sendPingNow: (rider: ActorSession, overrideCoords?: Coords, quiet?: boolean, heading?: number) => Promise<void>
  stepTowardTarget: (rider: ActorSession, target: AutoDriveTarget, stepKm?: number) => Promise<boolean>
}

const RiderTelemetryContext = createContext<RiderTelemetryContextValue | null>(null)

export function RiderTelemetryProvider({ children }: { children: React.ReactNode }) {
  const { sessions, pushToast, pushApiError } = useSession()
  const [byRider, setByRider] = useState<Record<string, RiderTelemetryState>>(() => {
    const saved = loadSavedCoords()
    const init: Record<string, RiderTelemetryState> = {}
    for (const [id, c] of Object.entries(saved)) {
      init[id] = defaultState(c)
    }
    return init
  })

  const stateRef = useRef(byRider)
  stateRef.current = byRider
  const ridersRef = useRef(sessions.riders)
  ridersRef.current = sessions.riders

  const patchRider = useCallback(
    (riderId: string, updater: (prev: RiderTelemetryState) => RiderTelemetryState) => {
      setByRider((prev) => {
        const current = prev[riderId] ?? defaultState()
        const next = updater(current)
        const updated = { ...prev, [riderId]: next }
        stateRef.current = updated
        if (next.coords !== current.coords) {
          try {
            const coordsMap: Record<string, Coords> = {}
            for (const [id, st] of Object.entries(updated)) {
              coordsMap[id] = st.coords
            }
            localStorage.setItem(COORDS_STORAGE_KEY, JSON.stringify(coordsMap))
          } catch {
            // Ignore storage errors
          }
        }
        return updated
      })
    },
    [],
  )

  const sendPingNow = useCallback(
    async (rider: ActorSession, overrideCoords?: Coords, quiet = false, heading = 45) => {
      const st = stateRef.current[rider.id] ?? defaultState()
      const pos = overrideCoords ?? st.coords
      if (overrideCoords) {
        patchRider(rider.id, (prev) => ({ ...prev, coords: overrideCoords }))
      }
      try {
        const { data } = await apiFetch<PingResponse>(`/api/riders/${rider.id}/location`, {
          method: 'POST',
          token: rider.token,
          body: JSON.stringify({
            lat: pos.lat,
            lng: pos.lng,
            speed_mps: Number((st.speedKmh / 3.6).toFixed(2)),
            heading,
          }),
        })
        patchRider(rider.id, (prev) => ({ ...prev, lastPingAt: data.recorded_at }))
        if (!quiet) {
          pushToast({
            kind: 'success',
            title: 'GPS ping recorded',
            detail: `${pos.lat.toFixed(4)}, ${pos.lng.toFixed(4)}`,
          })
        }
      } catch (err) {
        if (!quiet) {
          pushApiError(err, 'GPS ping failed')
        }
      }
    },
    [patchRider, pushToast, pushApiError],
  )

  const stepTowardTarget = useCallback(
    async (rider: ActorSession, target: AutoDriveTarget, stepKm = 0.25): Promise<boolean> => {
      const st = stateRef.current[rider.id] ?? defaultState()
      const { next, arrived } = advanceToward(st.coords, target, stepKm)
      const hdg = bearingDeg(st.coords, target)
      patchRider(rider.id, (prev) => ({
        ...prev,
        coords: next,
        autoDriveTarget: arrived && prev.autoDriveTarget?.orderId === target.orderId ? null : prev.autoDriveTarget,
      }))
      await sendPingNow(rider, next, true, hdg)
      if (arrived) {
        pushToast({
          kind: 'success',
          title: `Reached ${target.label} location`,
          detail: `${target.lat.toFixed(4)}, ${target.lng.toFixed(4)}`,
        })
      }
      return arrived
    },
    [patchRider, sendPingNow, pushToast],
  )

  const setOnline = useCallback(
    (rider: ActorSession, online: boolean) => {
      patchRider(rider.id, (prev) => ({
        ...prev,
        online,
        autoDriveTarget: online ? prev.autoDriveTarget : null,
      }))
      if (online) {
        void sendPingNow(rider, undefined, true)
        pushToast({
          kind: 'success',
          title: `${rider.label} is Online`,
          detail: 'Sending live GPS pings every 5s even while you switch tabs.',
        })
      } else {
        pushToast({
          kind: 'info',
          title: `${rider.label} paused auto-ping`,
          detail: 'Rider goes offline in Redis after 60s without a ping.',
        })
      }
    },
    [patchRider, sendPingNow, pushToast],
  )

  const setCoords = useCallback(
    (riderId: string, coords: Coords) => {
      patchRider(riderId, (prev) => ({ ...prev, coords }))
    },
    [patchRider],
  )

  const setSpeedKmh = useCallback(
    (riderId: string, speedKmh: number) => {
      patchRider(riderId, (prev) => ({ ...prev, speedKmh }))
    },
    [patchRider],
  )

  const setAutoDriveTarget = useCallback(
    (riderId: string, target: AutoDriveTarget | null) => {
      const rider = ridersRef.current.find((r) => r.id === riderId)
      patchRider(riderId, (prev) => ({
        ...prev,
        autoDriveTarget: target,
        online: target ? true : prev.online,
      }))
      if (target && rider) {
        const st = stateRef.current[riderId] ?? defaultState()
        const stepKm = Math.max(0.12, (st.speedKmh / 3.6) * 5 / 1000 * 3)
        void stepTowardTarget(rider, target, stepKm)
      }
    },
    [patchRider, stepTowardTarget],
  )

  // Single persistent 5-second loop above <Routes> — stays alive across ALL tabs
  useEffect(() => {
    const id = window.setInterval(() => {
      const current = stateRef.current
      for (const rider of ridersRef.current) {
        const st = current[rider.id]
        if (!st?.online) continue
        if (st.autoDriveTarget) {
          // Smooth demo pace: ~3x real speed (~100–200m per 5s tick) so movement is clearly visible on /track
          const stepKm = Math.max(0.12, (st.speedKmh / 3.6) * 5 / 1000 * 3)
          void stepTowardTarget(rider, st.autoDriveTarget, stepKm)
        } else {
          void sendPingNow(rider, undefined, true)
        }
      }
    }, PING_INTERVAL_MS)
    return () => window.clearInterval(id)
  }, [sendPingNow, stepTowardTarget])

  const getState = useCallback(
    (riderId: string | undefined): RiderTelemetryState => {
      if (!riderId) return defaultState()
      return byRider[riderId] ?? defaultState()
    },
    [byRider],
  )

  const onlineCount = useMemo(
    () => sessions.riders.filter((r) => byRider[r.id]?.online).length,
    [sessions.riders, byRider],
  )

  const value = useMemo(
    () => ({
      getState,
      onlineCount,
      setOnline,
      setCoords,
      setSpeedKmh,
      setAutoDriveTarget,
      sendPingNow,
      stepTowardTarget,
    }),
    [getState, onlineCount, setOnline, setCoords, setSpeedKmh, setAutoDriveTarget, sendPingNow, stepTowardTarget],
  )

  return <RiderTelemetryContext.Provider value={value}>{children}</RiderTelemetryContext.Provider>
}

export function useRiderTelemetry() {
  const ctx = useContext(RiderTelemetryContext)
  if (!ctx) throw new Error('useRiderTelemetry must be used inside RiderTelemetryProvider')
  return ctx
}
