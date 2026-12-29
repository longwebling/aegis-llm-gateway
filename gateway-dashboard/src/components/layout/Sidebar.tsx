import { FlaskConical, LayoutDashboard, Network, Presentation, ScrollText } from 'lucide-react'
import { NavLink } from 'react-router-dom'
import { StatusDot } from '@/components/ui/primitives'
import { enterFullscreen } from '@/lib/fullscreen'
import { useOverview } from '@/lib/queries'
import { cn } from '@/lib/utils'

const NAV = [
  { to: '/', label: '总览', icon: LayoutDashboard, end: true },
  { to: '/playground', label: 'Playground', icon: FlaskConical },
  { to: '/channels', label: '通道与路由', icon: Network },
  { to: '/audit', label: '调用审计', icon: ScrollText },
]

export function Sidebar() {
  const { data } = useOverview()
  const flags = data
    ? [
        { label: 'API Key 鉴权', on: data.authEnabled },
        { label: `限流 · ${data.rateLimitMode}`, on: true },
        { label: '语义缓存', on: data.semanticCacheEnabled },
        { label: '安全护栏', on: data.guardrailEnabled },
      ]
    : []

  return (
    <aside className="hidden md:flex w-[228px] shrink-0 flex-col border-r border-line bg-sidebar">
      <div className="flex h-14 items-center gap-2.5 border-b border-line px-4">
        <img src={`${import.meta.env.BASE_URL}aegis.svg`} alt="" className="size-6" />
        <div className="leading-tight min-w-0">
          <div className="font-display text-[14.5px] font-semibold tracking-[-0.02em] text-fg">Aegis</div>
          <div className="text-[11px] text-subtle truncate">LLM Gateway Console</div>
        </div>
      </div>

      <div className="px-2.5 pt-4">
        <div className="px-2.5 pb-1.5 text-[10.5px] font-medium uppercase tracking-[0.08em] text-subtle">
          Console
        </div>
        <nav className="flex flex-col gap-0.5">
          {NAV.map(({ to, label, icon: Icon, end }) => (
            <NavLink
              key={to}
              to={to}
              end={end}
              className={({ isActive }) =>
                cn(
                  'relative flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] transition-colors focus-ring',
                  isActive
                    ? 'bg-elevated text-fg font-medium before:absolute before:left-0 before:top-1.5 before:bottom-1.5 before:w-[2px] before:rounded-full before:bg-accent-soft'
                    : 'text-muted hover:bg-elevated/55 hover:text-fg',
                )
              }
            >
              <Icon className="size-4 stroke-[1.75] opacity-85" />
              {label}
            </NavLink>
          ))}
        </nav>

        <div className="my-3 h-px bg-line mx-2" />

        <div className="px-2.5 pb-1.5 text-[10.5px] font-medium uppercase tracking-[0.08em] text-subtle">
          Showcase
        </div>
        <NavLink
          to="/showcase"
          onClick={() => enterFullscreen()}
          className="flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] text-muted hover:bg-elevated/55 hover:text-fg transition-colors focus-ring"
        >
          <Presentation className="size-4 stroke-[1.75] opacity-85" />
          演示模式
          <kbd className="ml-auto rounded border border-line bg-bg px-1.5 py-0.5 text-[10px] text-subtle font-mono leading-none">
            F
          </kbd>
        </NavLink>
      </div>

      <div className="mt-auto border-t border-line px-4 py-4">
        <div className="mb-2.5 text-[10.5px] font-medium uppercase tracking-[0.08em] text-subtle">
          Governance
        </div>
        <div className="space-y-2">
          {flags.map((f) => (
            <div key={f.label} className="flex items-center justify-between gap-2 text-[12px]">
              <span className="text-muted truncate">{f.label}</span>
              <span className="inline-flex items-center gap-1.5 text-[11px] font-mono text-subtle">
                <StatusDot color={f.on ? 'hsl(var(--ok))' : 'hsl(var(--subtle))'} />
                {f.on ? 'ON' : 'OFF'}
              </span>
            </div>
          ))}
        </div>
        <div className="mt-4 pt-3 border-t border-line/70 text-[11px] text-subtle font-mono">
          v0.1.0 · WebFlux · R4j
        </div>
      </div>
    </aside>
  )
}
