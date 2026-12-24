import { FlaskConical, LayoutDashboard, Network, Presentation, ScrollText } from 'lucide-react'
import { useEffect, useState } from 'react'
import { BrowserRouter, Navigate, NavLink, Outlet, Route, Routes, useLocation, useNavigate } from 'react-router-dom'
import { Sidebar } from '@/components/layout/Sidebar'
import { Topbar } from '@/components/layout/Topbar'
import { enterFullscreen, toggleFullscreen } from '@/lib/fullscreen'
import { RangeContext, type RangeKey } from '@/lib/queries'
import { cn } from '@/lib/utils'
import Audit from '@/pages/Audit'
import Channels from '@/pages/Channels'
import Overview from '@/pages/Overview'
import Playground from '@/pages/Playground'
import Showcase from '@/pages/Showcase'

const MOBILE_NAV = [
  { to: '/', label: '总览', icon: LayoutDashboard, end: true },
  { to: '/playground', label: '测试', icon: FlaskConical },
  { to: '/channels', label: '通道', icon: Network },
  { to: '/audit', label: '审计', icon: ScrollText },
  { to: '/showcase', label: '演示', icon: Presentation },
]

function HotkeyHandler() {
  const navigate = useNavigate()
  const { pathname } = useLocation()

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || e.metaKey || e.ctrlKey || e.altKey) return
      if (e.key === 'f' || e.key === 'F') {
        e.preventDefault()
        if (pathname === '/showcase') {
          toggleFullscreen()
        } else {
          enterFullscreen()
          navigate('/showcase')
        }
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [navigate, pathname])

  return null
}

function ConsoleShell() {
  return (
    <div className="flex min-h-screen bg-bg text-fg">
      <Sidebar />
      <div className="flex flex-1 flex-col min-w-0">
        <Topbar />
        <nav className="flex md:hidden items-center gap-1 overflow-x-auto border-b border-line bg-bg px-3 py-1.5">
          {MOBILE_NAV.map(({ to, label, icon: Icon, end }) => (
            <NavLink
              key={to}
              to={to}
              end={end}
              onClick={to === '/showcase' ? () => enterFullscreen() : undefined}
              className={({ isActive }) =>
                cn(
                  'inline-flex items-center gap-1.5 rounded-md px-2.5 py-1 text-[12px] whitespace-nowrap',
                  isActive ? 'bg-elevated text-fg' : 'text-muted',
                )
              }
            >
              <Icon className="size-3.5" />
              {label}
            </NavLink>
          ))}
        </nav>
        <main className="flex-1 p-4 md:p-6 max-w-[1600px] w-full mx-auto">
          <Outlet />
        </main>
      </div>
    </div>
  )
}

function ConsoleShowcase() {
  const navigate = useNavigate()
  return <Showcase onExit={() => navigate('/')} />
}

export default function App() {
  const [range, setRange] = useState<RangeKey>('15m')

  return (
    <RangeContext.Provider value={{ range, setRange }}>
      <BrowserRouter basename={import.meta.env.BASE_URL}>
        <HotkeyHandler />
        <Routes>
          <Route path="/showcase" element={<ConsoleShowcase />} />
          <Route path="/war-room" element={<Navigate to="/showcase" replace />} />
          <Route element={<ConsoleShell />}>
            <Route path="/" element={<Overview />} />
            <Route path="/playground" element={<Playground />} />
            <Route path="/channels" element={<Channels />} />
            <Route path="/audit" element={<Audit />} />
          </Route>
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </BrowserRouter>
    </RangeContext.Provider>
  )
}
