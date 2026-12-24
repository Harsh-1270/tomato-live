import type { ApiErrorBody } from '../types/api'

const BASE_URL = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/+$/, '') || ''

export class ApiError extends Error {
  code: string
  status: number
  traceId?: string
  details?: Array<{ field: string; message: string }>

  constructor(status: number, code: string, message: string, traceId?: string, details?: Array<{ field: string; message: string }>) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.traceId = traceId
    this.details = details
  }
}

export function apiUrl(path: string): string {
  return `${BASE_URL}${path}`
}

export async function apiFetch<T>(
  path: string,
  options: RequestInit & { token?: string | null; rawBody?: string } = {},
): Promise<{ data: T; headers: Headers; status: number }> {
  const { token, rawBody, headers, body, ...rest } = options
  const hdrs = new Headers(headers)
  if (token) {
    hdrs.set('Authorization', `Bearer ${token}`)
  }
  const finalBody = rawBody !== undefined ? rawBody : body
  if (finalBody !== undefined && !hdrs.has('Content-Type')) {
    hdrs.set('Content-Type', 'application/json')
  }

  const res = await fetch(apiUrl(path), { ...rest, headers: hdrs, body: finalBody })
  const text = await res.text()
  let parsed: unknown = null
  if (text) {
    try {
      parsed = JSON.parse(text)
    } catch {
      parsed = null
    }
  }

  if (!res.ok) {
    const errBody = parsed as ApiErrorBody | null
    const e = errBody?.error
    throw new ApiError(
      res.status,
      e?.code || `HTTP_${res.status}`,
      e?.message || res.statusText || 'Request failed',
      e?.trace_id || res.headers.get('X-Trace-Id') || undefined,
      e?.details,
    )
  }

  return { data: parsed as T, headers: res.headers, status: res.status }
}

/**
 * Computes Stripe-style HMAC-SHA256 header using the browser's Web Crypto API
 * for the interactive Sandbox Payment Webhook Tester on /track.
 */
export async function signWebhookHmac(secret: string, rawBody: string): Promise<string> {
  const t = Math.floor(Date.now() / 1000)
  const enc = new TextEncoder()
  const key = await crypto.subtle.importKey(
    'raw',
    enc.encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  )
  const sig = await crypto.subtle.sign('HMAC', key, enc.encode(`${t}.${rawBody}`))
  const hex = Array.from(new Uint8Array(sig))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('')
  return `t=${t},v1=${hex}`
}

/**
 * Decodes a Geohash string into Leaflet LatLng bounds [[latMin, lngMin], [latMax, lngMax]]
 * so Surge cells render accurately on the Ops Command Center map.
 */
export function geohashBounds(hash: string): [[number, number], [number, number]] {
  const BASE32 = '0123456789bcdefghjkmnpqrstuvwxyz'
  const BITS = [16, 8, 4, 2, 1]
  let latMin = -90, latMax = 90
  let lngMin = -180, lngMax = 180
  let even = true
  for (const ch of hash) {
    const cd = BASE32.indexOf(ch)
    if (cd < 0) continue
    for (const mask of BITS) {
      if (even) {
        const mid = (lngMin + lngMax) / 2
        if (cd & mask) lngMin = mid
        else lngMax = mid
      } else {
        const mid = (latMin + latMax) / 2
        if (cd & mask) latMin = mid
        else latMax = mid
      }
      even = !even
    }
  }
  return [
    [latMin, lngMin],
    [latMax, lngMax],
  ]
}
