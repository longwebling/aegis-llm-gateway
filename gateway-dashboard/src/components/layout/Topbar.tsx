import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Eraser, Presentation, RotateCcw } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router-dom'
import { api } from '@/lib/api'
import { enterFullscreen } from '@/lib/fullscreen'
import { useLiveEvents } from '@/lib/live-events'
import { RANGES, useRange, type RangeKey } from '@/lib/queries'
import { Button, Segmented, StatusDot } from '@/components/ui/primitives'

const TITLES: Record<string, { title: string; hint: string }> = {
  '/': { title: '总览', hint: '网关吞吐、延迟、缓存与拦截的实时全景' },
  '/playground': { title: 'Playground', hint: '在线发送请求，观察流式透传、脱敏、缓存回放与拦截' },
  '/channels': { title: '通道与路由', hint: '上游通道健康度、Resilience4j 熔断与动态路由策略' },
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
    live: { color: 'hsl(var(--ok))', text: '实时' },
    connecting: { color: 'hsl(var(--warn))', text: '连接中' },
    down: { color: 'hsl(var(--bad))', text: '已断开' },
  }[status]

  return (
    <header className="sticky top-0 z-20 flex h-14 items-center gap-4 border-b border-line bg-bg/80 px-6 backdrop-blur">
      <div className="min-w-0">
        <div className="text-[14px] font-semibold leading-tight">{meta.title}</div>
        <div className="text-[12px] text-subtle truncate">{meta.hint}</div>
      </div>
      <div className="ml-auto flex items-center gap-2">
        <span className="hidden sm:inline-flex items-center gap-2 rounded-full border border-line px-2.5 h-7 text-[12px] text-muted">
          <StatusDot color={statusView.color} pulse={status === 'live'} />
          SSE {statusView.text}
        </span>
        <Segmented<RangeKey>
          value={range}
          onChange={setRange}
          options={(Object.keys(RANGES) as RangeKey[]).map((k) => ({ value: k, label: RANGES[k].label }))}
        />
        <Button size="sm" onClick={() => clearCache.mutate()} disabled={clearCache.isPending} title="清空语义缓存">
          <Eraser /> <span className="hidden lg:inline">清空缓存</span>
        </Button>
        <Button size="sm" onClick={() => reset.mutate()} disabled={reset.isPending} title="重置统计">
          <RotateCcw /> <span className="hidden lg:inline">重置统计</span>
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
          <Presentation /> <span className="hidden lg:inline">演示</span>
        </Button>
      </div>
    </header>
  )
}
