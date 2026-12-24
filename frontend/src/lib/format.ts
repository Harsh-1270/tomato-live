import type { DelayReason, OrderStatus, PaymentStatus } from '../types/api'

export function shortId(id?: string | null): string {
  if (!id) return '—'
  if (id.length <= 13) return id
  return `${id.slice(0, 9)}…${id.slice(-4)}`
}

export function formatMoney(amount: number | string | null | undefined): string {
  if (amount === null || amount === undefined) return '₹0.00'
  const num = Number(amount)
  if (Number.isNaN(num)) return String(amount)
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(num)
}

export function formatElapsed(fromIso?: string | null): string {
  if (!fromIso) return '—'
  const sec = Math.max(0, Math.floor((Date.now() - new Date(fromIso).getTime()) / 1000))
  if (sec < 60) return `${sec}s`
  const min = Math.floor(sec / 60)
  if (min < 60) return `${min}m ${sec % 60}s`
  return `${Math.floor(min / 60)}h ${min % 60}m`
}

export function formatTime(iso?: string | null): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

export function formatEta(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) return '—'
  if (seconds <= 0) return 'Arrived'
  const mins = Math.ceil(seconds / 60)
  return mins <= 1 ? '< 1 min' : `${mins} min`
}

export const ORDER_STATUS_STYLE: Record<OrderStatus, { bg: string; text: string; dot: string; border: string; label: string }> = {
  PLACED: { bg: 'bg-slate-100', text: 'text-slate-700', dot: 'bg-slate-400', border: 'border-slate-200', label: 'Placed' },
  ACCEPTED: { bg: 'bg-sky-50', text: 'text-sky-700', dot: 'bg-sky-500', border: 'border-sky-200', label: 'Accepted' },
  READY: { bg: 'bg-amber-50', text: 'text-amber-800', dot: 'bg-amber-500', border: 'border-amber-200', label: 'Ready' },
  PICKED_UP: { bg: 'bg-indigo-50', text: 'text-indigo-700', dot: 'bg-indigo-500', border: 'border-indigo-200', label: 'In Transit' },
  DELIVERED: { bg: 'bg-emerald-50', text: 'text-emerald-700', dot: 'bg-emerald-500', border: 'border-emerald-200', label: 'Delivered' },
  CANCELLED: { bg: 'bg-rose-50', text: 'text-rose-700', dot: 'bg-rose-500', border: 'border-rose-200', label: 'Cancelled' },
}

export const PAYMENT_STATUS_STYLE: Record<PaymentStatus, string> = {
  PENDING: 'bg-amber-50 text-amber-700 border-amber-200',
  PAID: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  REFUND_PENDING: 'bg-orange-50 text-orange-700 border-orange-200',
  REFUNDED: 'bg-slate-100 text-slate-600 border-slate-200',
}

export const DELAY_LABEL: Record<DelayReason, string> = {
  ON_TIME: 'On time',
  CANCELLED: 'Cancelled',
  PAYMENT_PENDING: 'Payment pending',
  KITCHEN_DELAY: 'Kitchen delay',
  NO_RIDER_AVAILABLE: 'No rider available',
  OFFER_TIMEOUT_RETRY: 'Offer retry',
  RIDER_GPS_STALE: 'GPS stale',
  SLOW_TRANSIT: 'Slow transit',
}

export function copyText(text: string): Promise<void> {
  return navigator.clipboard?.writeText(text) ?? Promise.resolve()
}
