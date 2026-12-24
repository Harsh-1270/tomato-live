import React, { useState } from 'react'
import { X, ShieldCheck, FlaskConical, UserPlus } from 'lucide-react'
import { apiFetch } from '../lib/api'
import { useSession } from '../lib/session'
import type { AuthResponse, Role } from '../types/api'
import { Spinner } from './ui'

export function AuthModal({
  open,
  defaultTab = 'login',
  onClose,
}: {
  open: boolean
  defaultTab?: 'login' | 'register' | 'sandbox'
  onClose: () => void
}) {
  const { addActor, provisionSandbox, pushToast, pushApiError } = useSession()
  const [tab, setTab] = useState<'login' | 'register' | 'sandbox'>(defaultTab)
  const [busy, setBusy] = useState(false)

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [name, setName] = useState('')
  const [role, setRole] = useState<Role>('CUSTOMER')

  if (!open) return null

  const submitLogin = async (e: React.FormEvent) => {
    e.preventDefault()
    setBusy(true)
    try {
      const { data } = await apiFetch<AuthResponse>('/api/auth/login', {
        method: 'POST',
        body: JSON.stringify({ email, password }),
      })
      addActor({
        id: data.id,
        token: data.token,
        label: data.name || data.email,
        role: data.role,
        capacity: data.capacity ?? undefined,
      })
      pushToast({ kind: 'success', title: `Signed in as ${data.role}`, detail: data.email })
      onClose()
    } catch (err) {
      pushApiError(err, 'Login failed')
    } finally {
      setBusy(false)
    }
  }

  const submitRegister = async (e: React.FormEvent) => {
    e.preventDefault()
    setBusy(true)
    try {
      const { data } = await apiFetch<AuthResponse>('/api/auth/register', {
        method: 'POST',
        body: JSON.stringify({
          email,
          password,
          name,
          role,
          lat: role === 'RESTAURANT' ? 12.9716 : undefined,
          lng: role === 'RESTAURANT' ? 77.5946 : undefined,
          rider_capacity: role === 'RIDER' ? 2 : undefined,
        }),
      })
      addActor({
        id: data.id,
        token: data.token,
        label: data.name,
        role: data.role,
        capacity: data.capacity ?? undefined,
      })
      pushToast({ kind: 'success', title: `Account created (${data.role})`, detail: data.email })
      onClose()
    } catch (err) {
      pushApiError(err, 'Registration failed')
    } finally {
      setBusy(false)
    }
  }

  const runSandbox = async () => {
    setBusy(true)
    try {
      await provisionSandbox()
      onClose()
    } catch (err) {
      pushApiError(err, 'Could not provision sandbox actors (is EVAL_ENDPOINTS_ENABLED=true?)')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="fixed inset-0 z-[9000] flex items-center justify-center bg-slate-950/45 p-4 backdrop-blur-[1px]">
      <div className="w-full max-w-md rounded-xl border border-slate-200 bg-white shadow-pop">
        <div className="flex items-center justify-between border-b border-slate-100 px-5 py-4">
          <div>
            <h2 className="text-sm font-semibold text-slate-900">Access &amp; Actor Sessions</h2>
            <p className="text-xs text-slate-500">Sign in with JWT credentials or provision evaluation actors.</p>
          </div>
          <button onClick={onClose} className="rounded-md p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-700">
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="flex gap-1 border-b border-slate-100 bg-slate-50/70 px-5 pt-2.5">
          {[
            { id: 'login' as const, label: 'Sign In', icon: ShieldCheck },
            { id: 'register' as const, label: 'Register', icon: UserPlus },
            { id: 'sandbox' as const, label: 'Sandbox', icon: FlaskConical },
          ].map((t) => {
            const Icon = t.icon
            const active = tab === t.id
            return (
              <button
                key={t.id}
                onClick={() => setTab(t.id)}
                className={`inline-flex items-center gap-1.5 border-b-2 px-3 py-2 text-xs font-medium transition ${
                  active
                    ? 'border-brand-500 text-slate-900'
                    : 'border-transparent text-slate-500 hover:text-slate-800'
                }`}
              >
                <Icon className="h-3.5 w-3.5" />
                {t.label}
              </button>
            )
          })}
        </div>

        <div className="p-5">
          {tab === 'login' && (
            <form onSubmit={submitLogin} className="space-y-3.5">
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Email</label>
                <input
                  type="email"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="admin@tomato.local"
                  className="w-full rounded-lg border border-slate-200 px-3 py-2 text-xs outline-none focus:border-slate-400 focus:ring-2 focus:ring-slate-100"
                />
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Password</label>
                <input
                  type="password"
                  required
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="••••••••"
                  className="w-full rounded-lg border border-slate-200 px-3 py-2 text-xs outline-none focus:border-slate-400 focus:ring-2 focus:ring-slate-100"
                />
              </div>
              <p className="text-[11px] text-slate-500">
                For the Ops Command Center (<code className="font-mono">/ops</code>), sign in with the bootstrapped <code className="font-mono">APP_ADMIN_EMAIL</code> account.
              </p>
              <button
                type="submit"
                disabled={busy}
                className="flex w-full items-center justify-center gap-2 rounded-lg bg-slate-900 px-3 py-2 text-xs font-semibold text-white hover:bg-slate-800 disabled:opacity-60"
              >
                {busy && <Spinner className="h-3.5 w-3.5" />}
                Sign In
              </button>
            </form>
          )}

          {tab === 'register' && (
            <form onSubmit={submitRegister} className="space-y-3">
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Role</label>
                <select
                  value={role}
                  onChange={(e) => setRole(e.target.value as Role)}
                  className="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none focus:border-slate-400"
                >
                  <option value="CUSTOMER">Customer</option>
                  <option value="RESTAURANT">Restaurant</option>
                  <option value="RIDER">Rider (capacity 2)</option>
                </select>
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Full Name</label>
                <input
                  required
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  placeholder="Spice Route Kitchen"
                  className="w-full rounded-lg border border-slate-200 px-3 py-2 text-xs outline-none focus:border-slate-400"
                />
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Email</label>
                <input
                  type="email"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="kitchen@example.com"
                  className="w-full rounded-lg border border-slate-200 px-3 py-2 text-xs outline-none focus:border-slate-400"
                />
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-700">Password</label>
                <input
                  type="password"
                  required
                  minLength={6}
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="Min 6 characters"
                  className="w-full rounded-lg border border-slate-200 px-3 py-2 text-xs outline-none focus:border-slate-400"
                />
              </div>
              <button
                type="submit"
                disabled={busy}
                className="flex w-full items-center justify-center gap-2 rounded-lg bg-brand-500 px-3 py-2 text-xs font-semibold text-white hover:bg-brand-600 disabled:opacity-60"
              >
                {busy && <Spinner className="h-3.5 w-3.5" />}
                Create Account
              </button>
            </form>
          )}

          {tab === 'sandbox' && (
            <div className="space-y-4">
              <div className="rounded-lg border border-slate-200 bg-slate-50 p-3.5 text-xs text-slate-600 leading-relaxed">
                Calls <code className="rounded bg-white px-1 py-0.5 font-mono text-[11px] text-slate-800 border border-slate-200">POST /api/eval/actors</code> to provision
                <strong> 2 kitchens</strong>, <strong>2 customers</strong>, and <strong>3 riders</strong> (capacity 2, starting offline) near Bengaluru <code className="font-mono">12.9716, 77.5946</code>.
                Tokens are stored locally in your browser so you can move seamlessly between Customer, Kitchen, and Rider views.
              </div>
              <button
                type="button"
                disabled={busy}
                onClick={runSandbox}
                className="flex w-full items-center justify-center gap-2 rounded-lg bg-brand-500 px-3 py-2.5 text-xs font-semibold text-white hover:bg-brand-600 disabled:opacity-60"
              >
                {busy ? <Spinner className="h-3.5 w-3.5" /> : <FlaskConical className="h-3.5 w-3.5" />}
                Provision Sandbox Actors
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
