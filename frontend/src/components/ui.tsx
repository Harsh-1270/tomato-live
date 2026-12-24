import React, { useState } from 'react'
import { Check, Copy, X, AlertCircle, CheckCircle2, Info, AlertTriangle, Loader2 } from 'lucide-react'
import type { DelayReason, OrderStatus, PaymentStatus } from '../types/api'
import { DELAY_LABEL, ORDER_STATUS_STYLE, PAYMENT_STATUS_STYLE, copyText, shortId } from '../lib/format'
import { useSession } from '../lib/session'

export function TomatoLogo({ size = 24 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 28 28" fill="none" aria-hidden="true">
      <rect width="28" height="28" rx="7" fill="#DC2626" />
      <circle cx="14" cy="15.5" r="7" fill="#FFFFFF" fillOpacity="0.96" />
      <path d="M14 6.5C15.5 8.2 17 8.8 18.5 8.5C17 9.9 15.6 10.2 14 9.7C12.4 10.2 11 9.9 9.5 8.5C11 8.8 12.5 8.2 14 6.5Z" fill="#FCA5A5" />
      <circle cx="14" cy="15.5" r="2.2" fill="#DC2626" />
    </svg>
  )
}

export function StatusBadge({ status }: { status: OrderStatus }) {
  const s = ORDER_STATUS_STYLE[status]
  return (
    <span className={`inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium ${s.bg} ${s.text} ${s.border}`}>
      <span className={`h-1.5 w-1.5 rounded-full ${s.dot}`} />
      {s.label}
    </span>
  )
}

export function PaymentBadge({ status }: { status: PaymentStatus }) {
  return (
    <span className={`inline-flex items-center rounded border px-1.5 py-0.5 text-[10px] font-semibold tracking-wide uppercase ${PAYMENT_STATUS_STYLE[status]}`}>
      {status.replace('_', ' ')}
    </span>
  )
}

export function DelayBadge({ reason, severity }: { reason: DelayReason; severity?: string | null }) {
  const cls =
    reason === 'ON_TIME'
      ? 'bg-emerald-50 text-emerald-700 border-emerald-200'
      : severity === 'CRITICAL'
        ? 'bg-rose-50 text-rose-700 border-rose-200'
        : reason === 'CANCELLED'
          ? 'bg-slate-100 text-slate-600 border-slate-200'
          : 'bg-amber-50 text-amber-800 border-amber-200'
  return (
    <span className={`inline-flex items-center rounded border px-1.5 py-0.5 text-[10px] font-semibold tracking-wide uppercase ${cls}`}>
      {DELAY_LABEL[reason] || reason}
    </span>
  )
}

export function CopyId({ id, className = '' }: { id?: string | null; className?: string }) {
  const [copied, setCopied] = useState(false)
  if (!id) return <span className="text-slate-400">—</span>
  return (
    <button
      type="button"
      onClick={(e) => {
        e.stopPropagation()
        void copyText(id)
        setCopied(true)
        setTimeout(() => setCopied(false), 1200)
      }}
      title={`Copy ${id}`}
      className={`group inline-flex items-center gap-1 font-mono text-[11px] text-slate-600 hover:text-slate-900 transition ${className}`}
    >
      <span>{shortId(id)}</span>
      {copied ? (
        <Check className="h-3 w-3 text-emerald-600" />
      ) : (
        <Copy className="h-3 w-3 opacity-0 group-hover:opacity-60 transition" />
      )}
    </button>
  )
}

export function Spinner({ className = 'h-4 w-4' }: { className?: string }) {
  return <Loader2 className={`animate-spin ${className}`} />
}

export function EmptyState({
  icon,
  title,
  description,
  action,
}: {
  icon: React.ReactNode
  title: string
  description: string
  action?: React.ReactNode
}) {
  return (
    <div className="flex flex-col items-center justify-center rounded-xl border border-dashed border-slate-200 bg-white px-6 py-12 text-center">
      <div className="mb-3 flex h-10 w-10 items-center justify-center rounded-lg border border-slate-200 bg-slate-50 text-slate-500">
        {icon}
      </div>
      <h3 className="text-sm font-semibold text-slate-900">{title}</h3>
      <p className="mt-1 max-w-sm text-xs leading-relaxed text-slate-500">{description}</p>
      {action && <div className="mt-4">{action}</div>}
    </div>
  )
}

export function ToastHost() {
  const { toasts, dismissToast } = useSession()
  if (toasts.length === 0) return null
  return (
    <div className="fixed bottom-4 right-4 z-[9999] flex w-80 flex-col gap-2">
      {toasts.map((t) => {
        const icon =
          t.kind === 'success' ? <CheckCircle2 className="h-4 w-4 text-emerald-600 shrink-0 mt-0.5" /> :
          t.kind === 'error' ? <AlertCircle className="h-4 w-4 text-rose-600 shrink-0 mt-0.5" /> :
          t.kind === 'warn' ? <AlertTriangle className="h-4 w-4 text-amber-600 shrink-0 mt-0.5" /> :
          <Info className="h-4 w-4 text-sky-600 shrink-0 mt-0.5" />
        const border =
          t.kind === 'error' ? 'border-rose-200' :
          t.kind === 'success' ? 'border-emerald-200' :
          t.kind === 'warn' ? 'border-amber-200' : 'border-slate-200'
        return (
          <div
            key={t.id}
            className={`flex items-start gap-2.5 rounded-lg border ${border} bg-white p-3 shadow-pop text-xs`}
          >
            {icon}
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-1.5 flex-wrap">
                {t.code && (
                  <span className="rounded bg-slate-100 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-slate-700">
                    {t.code}
                  </span>
                )}
                <p className="font-medium text-slate-900 break-words">{t.title}</p>
              </div>
              {t.detail && <p className="mt-0.5 text-slate-500">{t.detail}</p>}
              {t.traceId && (
                <p className="mt-1 font-mono text-[10px] text-slate-400">trace: {t.traceId}</p>
              )}
            </div>
            <button
              onClick={() => dismissToast(t.id)}
              className="text-slate-400 hover:text-slate-600"
              aria-label="Dismiss"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        )
      })}
    </div>
  )
}
