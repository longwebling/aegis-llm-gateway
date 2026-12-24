import { FlaskConical, LayoutDashboard, Network, Presentation, ScrollText } from 'lucide-react'
import { NavLink } from 'react-router-dom'
import { useOverview } from '@/lib/queries'
import { enterFullscreen } from '@/lib/fullscreen'
import { cn } from '@/lib/utils'
import { StatusDot } from '@/components/ui/primitives'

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
    <aside className="hidden md:flex w-[220px] shrink-0 flex-col border-r border-line bg-bg">
      <div className="flex h-14 items-center gap-2.5 px-4">
        <img src={`${import.meta.env.BASE_URL}aegis.svg`} alt="" className="size-6" />
        <div className="leading-tight">
          <div className="text-[14px] font-semibold tracking-tight">Aegis</div>
          <div className="text-[11px] text-subtle">LLM Gateway Console</div>
        </div>
      </div>

      <nav className="flex flex-col gap-0.5 px-2 pt-2">
        {NAV.map(({ to, label, icon: Icon, end }) => (
          <NavLink
            key={to}
            to={to}
            end={end}
            className={({ isActive }) =>
              cn(
                'group flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] transition-colors focus-ring',
                isActive ? 'bg-elevated text-fg' : 'text-muted hover:bg-elevated/60 hover:text-fg',
              )
            }
          >
            <Icon className="size-4 opacity-80" />
            {label}
          </NavLink>
        ))}
        <div className="my-2 h-px bg-line mx-2" />
        <NavLink
          to="/showcase"
          onClick={() => enterFullscreen()}
          className="flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] text-muted hover:bg-elevated/60 hover:text-fg transition-colors focus-ring"
        >
          <Presentation className="size-4 opacity-80" />
          演示模式
          <span className="ml-auto rounded border border-line px-1 text-[10px] text-subtle font-mono">F</span>
        </NavLink>
      </nav>

      <div className="mt-auto px-4 pb-4">
        <div className="label mb-2">治理能力</div>
        <div className="space-y-1.5">
          {flags.map((f) => (
            <div key={f.label} className="flex items-center gap-2 text-[12px] text-muted">
              <StatusDot color={f.on ? 'hsl(var(--ok))' : 'hsl(var(--subtle))'} />
              {f.label}
            </div>
          ))}
        </div>
        <div className="mt-4 text-[11px] text-subtle font-mono">v0.1.0 · WebFlux · Resilience4j</div>
      </div>
    </aside>
  )
}
