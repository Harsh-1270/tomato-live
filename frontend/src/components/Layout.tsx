import { useState } from 'react'
import { NavLink, Outlet } from 'react-router-dom'
import {
  Map,
  Package,
  UtensilsCrossed,
  Bike,
  KeyRound,
  FlaskConical,
  Trash2,
  ExternalLink,
} from 'lucide-react'
import { useSession } from '../lib/session'
import { useRiderTelemetry } from '../lib/riderTelemetry'
import { TomatoLogo, ToastHost, Spinner } from './ui'
import { AuthModal } from './AuthModal'

const NAV_ITEMS = [
  { to: '/ops', label: 'Command Center', icon: Map },
  { to: '/track', label: 'Orders & Tracking', icon: Package },
  { to: '/kitchen', label: 'Kitchen Board', icon: UtensilsCrossed },
  { to: '/rider', label: 'Rider Dispatch', icon: Bike },
]

export function Layout() {
  const { sessions, provisionSandbox, clearSessions, pushApiError } = useSession()
  const { onlineCount } = useRiderTelemetry()
  const [authOpen, setAuthOpen] = useState(false)
  const [authTab, setAuthTab] = useState<'login' | 'register' | 'sandbox'>('login')
  const [seeding, setSeeding] = useState(false)

  const handleSeed = async () => {
    setSeeding(true)
    try {
      await provisionSandbox()
    } catch (err) {
      pushApiError(err, 'Failed to provision sandbox')
    } finally {
      setSeeding(false)
    }
  }

  return (
    <div className="flex h-screen overflow-hidden bg-[#F7F8FA]">
      {/* Fixed refined dark charcoal navigation rail */}
      <aside className="flex w-[232px] shrink-0 flex-col border-r border-sidebar-border bg-sidebar text-slate-300">
        <div className="flex h-14 items-center gap-2.5 border-b border-sidebar-border px-4">
          <TomatoLogo size={26} />
          <div className="min-w-0 leading-tight">
            <div className="text-[13px] font-semibold tracking-tight text-white">Tomato Live</div>
            <div className="text-[10px] font-medium uppercase tracking-wider text-slate-500">Dispatch Ops</div>
          </div>
        </div>

        <nav className="flex-1 space-y-0.5 px-2.5 py-3">
          <div className="mb-1.5 px-2.5 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
            Workspace
          </div>
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon
            return (
              <NavLink
                key={item.to}
                to={item.to}
                className={({ isActive }) =>
                  `group relative flex items-center gap-2.5 rounded-md px-2.5 py-2 text-[13px] font-medium transition ${
                    isActive
                      ? 'bg-white/10 text-white'
                      : 'text-slate-400 hover:bg-sidebar-hover hover:text-slate-100'
                  }`
                }
              >
                {({ isActive }) => (
                  <>
                    {isActive && (
                      <span className="absolute left-0 top-1.5 bottom-1.5 w-[2px] rounded-full bg-brand-500" />
                    )}
                    <Icon className={`h-4 w-4 shrink-0 ${isActive ? 'text-white' : 'text-slate-500 group-hover:text-slate-300'}`} strokeWidth={1.8} />
                    <span className="flex-1 truncate">{item.label}</span>
                    {item.to === '/rider' && onlineCount > 0 && (
                      <span
                        className="inline-flex items-center gap-1 rounded-full bg-emerald-500/15 px-1.5 py-0.5 text-[9px] font-semibold text-emerald-400"
                        title={`${onlineCount} rider${onlineCount > 1 ? 's' : ''} online (5s GPS ping)`}
                      >
                        <span className="h-1.5 w-1.5 rounded-full bg-emerald-400 animate-pulse" />
                        {onlineCount}
                      </span>
                    )}
                  </>
                )}
              </NavLink>
            )
          })}

          <div className="pt-4">
            <div className="mb-1.5 px-2.5 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
              Developer
            </div>
            <a
              href="/docs"
              target="_blank"
              rel="noreferrer"
              className="flex items-center justify-between rounded-md px-2.5 py-2 text-[13px] font-medium text-slate-400 hover:bg-sidebar-hover hover:text-slate-100 transition"
            >
              <span>OpenAPI Docs</span>
              <ExternalLink className="h-3.5 w-3.5 text-slate-600" />
            </a>
          </div>
        </nav>

        {/* Bottom Session Summary & Actions */}
        <div className="border-t border-sidebar-border p-3 space-y-2">
          <div className="rounded-lg border border-sidebar-border bg-[#161920] p-2.5 text-[11px]">
            <div className="mb-1.5 flex items-center justify-between">
              <span className="font-semibold uppercase tracking-wider text-[9px] text-slate-500">Active Sessions</span>
              {(sessions.admin || sessions.customers.length > 0 || sessions.riders.length > 0) && (
                <button
                  onClick={clearSessions}
                  title="Clear saved local sessions"
                  className="text-slate-500 hover:text-rose-400 transition"
                >
                  <Trash2 className="h-3 w-3" />
                </button>
              )}
            </div>
            <div className="grid grid-cols-2 gap-y-1 gap-x-2 tabular-nums text-slate-400">
              <span>Admin</span>
              <span className={`text-right font-medium ${sessions.admin ? 'text-emerald-400' : 'text-slate-600'}`}>
                {sessions.admin ? 'Signed in' : 'None'}
              </span>
              <span>Kitchens</span>
              <span className="text-right font-medium text-slate-200">{sessions.restaurants.length}</span>
              <span>Customers</span>
              <span className="text-right font-medium text-slate-200">{sessions.customers.length}</span>
              <span>Riders</span>
              <span className="text-right font-medium text-slate-200">{sessions.riders.length}</span>
            </div>
          </div>

          <button
            onClick={handleSeed}
            disabled={seeding}
            className="flex w-full items-center justify-center gap-1.5 rounded-md bg-brand-500 px-2.5 py-1.5 text-xs font-medium text-white hover:bg-brand-600 disabled:opacity-60 transition"
          >
            {seeding ? <Spinner className="h-3.5 w-3.5" /> : <FlaskConical className="h-3.5 w-3.5" />}
            Quick Sandbox
          </button>

          <button
            onClick={() => {
              setAuthTab('login')
              setAuthOpen(true)
            }}
            className="flex w-full items-center justify-center gap-1.5 rounded-md border border-sidebar-border bg-sidebar-hover px-2.5 py-1.5 text-xs font-medium text-slate-200 hover:bg-white/10 transition"
          >
            <KeyRound className="h-3.5 w-3.5 text-slate-400" />
            Sign In / Manage Roles
          </button>
        </div>
      </aside>

      {/* Main Content Area */}
      <main className="flex min-w-0 flex-1 flex-col overflow-hidden">
        <Outlet />
      </main>

      <AuthModal open={authOpen} defaultTab={authTab} onClose={() => setAuthOpen(false)} />
      <ToastHost />
    </div>
  )
}
