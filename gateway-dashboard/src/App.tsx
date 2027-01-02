import { useEffect, useState } from 'react'
import { BrowserRouter, Navigate, Outlet, Route, Routes, useLocation, useNavigate } from 'react-router-dom'
import { Topbar } from '@/components/layout/Topbar'
import { enterFullscreen, toggleFullscreen } from '@/lib/fullscreen'
import { RangeContext, type RangeKey } from '@/lib/queries'
import Audit from '@/pages/Audit'
import Channels from '@/pages/Channels'
import Overview from '@/pages/Overview'
import Playground from '@/pages/Playground'
import Showcase from '@/pages/Showcase'

function HotkeyHandler() {
  const navigate = useNavigate()
  const { pathname } = useLocation()

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName
      if (e.defaultPrevented || e.repeat || document.querySelector('[role="dialog"], [role="listbox"]')) return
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
  const { pathname } = useLocation()
  useEffect(() => {
    window.scrollTo(0, 0)
  }, [pathname])
  return (
    <div className="console">
      <Topbar />
      <main id="main" className="shell">
        <Outlet />
      </main>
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
