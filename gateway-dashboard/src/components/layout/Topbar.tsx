import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Eraser, Presentation, RotateCcw } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router-dom'
import { Button, Segmented, StatusDot } from '@/components/ui/primitives'
import { api } from '@/lib/api'
import { enterFullscreen } from '@/lib/fullscreen'
import { useLiveEvents } from '@/lib/live-events'
import { RANGES, useRange, type RangeKey } from '@/lib/queries'

const TITLES: Record<string, { title: string; hint: string }> = {
  '/': { title: '总览', hint: '网关吞吐、延迟分位、语义缓存与拦截全景' },
  '/playground': { title: 'Playground', hint: 'OpenAI 兼容接口实时测试与 7 阶治理轨迹回放' },
  '/channels': { title: '通道与路由', hint: '上游厂商通道健康度、Resilience4j 熔断与 Failover 路由' },
  '/audit': { title: '调用审计', hint: '异步可观测事件流（SSE 实时推送）' },
}

export function Topbar() {
  const { pathname } = useLocation()
  const navigate = useNavigate()
  const { range, setRange } = useRange()
  const { status, clear } = useLiveEvents()
  const qc = useQueryClient()
  const meta = TITLES[pathname] ?? TITLES['/']

  const reset = useMutation({
    mutationFn: api.resetMetrics,
    onSuccess: () => {
      clear()
      qc.invalidateQueries()
    },
  })
  const clearCache = useMutation({ mutationFn: api.clearCache })

  const statusView = {
    live: { color: 'hsl(var(--ok))', text: 'SSE 实时', pulse: false },
    connecting: { color: 'hsl(var(--warn))', text: 'SSE 重连中', pulse: true },
    down: { color: 'hsl(var(--bad))', text: 'SSE 已断开', pulse: false },
  }[status]

  return (
    <header className="sticky top-0 z-20 flex h-14 items-center gap-4 border-b border-line bg-bg/85 px-6 backdrop-blur">
      <div className="min-w-0">
        <h1 className="font-display text-[15px] font-semibold leading-tight tracking-[-0.015em] text-fg">
          {meta.title}
        </h1>
        <p className="mt-0.5 text-[12px] text-muted truncate">{meta.hint}</p>
      </div>

      <div className="ml-auto flex items-center gap-2">
        <span className="hidden sm:inline-flex items-center gap-2 rounded-md border border-line bg-panel px-2.5 h-7 text-[12px] text-muted">
          <StatusDot color={statusView.color} pulse={statusView.pulse} />
          {statusView.text}
        </span>

        <Segmented<RangeKey>
          value={range}
          onChange={setRange}
          options={(Object.keys(RANGES) as RangeKey[]).map((k) => ({ value: k, label: RANGES[k].label }))}
        />

        <span className="hidden sm:block h-4 w-px bg-line mx-0.5" aria-hidden="true" />

        <Button size="sm" variant="ghost" onClick={() => clearCache.mutate()} disabled={clearCache.isPending} title="清空语义缓存">
          <Eraser /> <span className="hidden xl:inline">清空缓存</span>
        </Button>
        <Button size="sm" variant="ghost" onClick={() => reset.mutate()} disabled={reset.isPending} title="重置统计">
          <RotateCcw /> <span className="hidden xl:inline">重置统计</span>
        </Button>

        <Button
          size="sm"
          variant="primary"
          onClick={() => {
            enterFullscreen()
            navigate('/showcase')
          }}
          title="演示模式 (F)"
        >
          <Presentation /> <span className="hidden lg:inline">演示模式</span>
        </Button>
      </div>
    </header>
  )
}
