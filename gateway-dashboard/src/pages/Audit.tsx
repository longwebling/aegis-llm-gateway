import { Pause, Play, Search } from 'lucide-react'
import { useMemo, useRef, useState } from 'react'
import { StageBadge, StatusBadge } from '@/components/EventBits'
import { Sheet } from '@/components/ui/sheet'
import { Badge, Button, Card, Empty } from '@/components/ui/primitives'
import { fmtMs, fmtTime, fmtUsd, STAGE_META } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import type { LlmCallEvent, Stage } from '@/lib/types'
import { cn } from '@/lib/utils'

const STAGES = Object.keys(STAGE_META) as Stage[]
type StatusFilter = 'all' | 'ok' | 'err'

export default function Audit() {
  const { events } = useLiveEvents()
  const [paused, setPaused] = useState(false)
  const frozen = useRef<LlmCallEvent[]>([])
  const [stages, setStages] = useState<Set<Stage>>(new Set())
  const [status, setStatus] = useState<StatusFilter>('all')
  const [q, setQ] = useState('')
  const [selected, setSelected] = useState<LlmCallEvent | null>(null)

  if (!paused) frozen.current = events
  const source = paused ? frozen.current : events

  const rows = useMemo(() => {
    const needle = q.trim().toLowerCase()
    return source.filter((e) => {
      if (stages.size && !stages.has(e.stage)) return false
      const ok = e.httpStatus >= 200 && e.httpStatus < 300
      if (status === 'ok' && !ok) return false
      if (status === 'err' && ok) return false
      if (needle && !`${e.traceId} ${e.logicalModel} ${e.actualChannel} ${e.errorCode ?? ''}`.toLowerCase().includes(needle)) return false
      return true
    })
  }, [source, stages, status, q])

  const toggleStage = (s: Stage) =>
    setStages((cur) => {
      const n = new Set(cur)
      if (n.has(s)) n.delete(s)
      else n.add(s)
      return n
    })

  return (
    <Card className="flex flex-col">
      <div className="flex flex-wrap items-center gap-2 border-b border-line px-4 py-3">
        <div className="relative">
          <Search className="absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-subtle" />
          <input className="input pl-8 w-[260px]" placeholder="搜索 traceId / 模型 / 通道 / 错误码" value={q} onChange={(e) => setQ(e.target.value)} />
        </div>
        <div className="flex flex-wrap gap-1">
          {STAGES.map((s) => (
            <button
              key={s}
              onClick={() => toggleStage(s)}
              className={cn(
                'inline-flex items-center gap-1.5 h-7 rounded-full border px-2.5 text-[12px] transition-colors focus-ring',
                stages.has(s) ? 'border-transparent bg-elevated text-fg' : 'border-line text-muted hover:text-fg',
              )}
            >
              <span className="size-1.5 rounded-full" style={{ background: STAGE_META[s].color }} />
              {STAGE_META[s].label}
            </button>
          ))}
        </div>
        <select className="input" value={status} onChange={(e) => setStatus(e.target.value as StatusFilter)}>
          <option value="all">全部状态</option>
          <option value="ok">仅成功</option>
          <option value="err">仅失败/拦截</option>
        </select>
        <div className="ml-auto flex items-center gap-2">
          <span className="text-[12px] text-subtle tnum">
            {rows.length} / {source.length} 条
          </span>
          <Button size="sm" onClick={() => setPaused((p) => !p)} variant={paused ? 'primary' : 'default'}>
            {paused ? <Play /> : <Pause />} {paused ? '继续' : '暂停'}
          </Button>
        </div>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full text-[13px]">
          <thead>
            <tr className="text-left text-[12px] text-subtle">
              <th className="px-4 py-2 font-medium">时间</th>
              <th className="px-2 py-2 font-medium">TraceId</th>
              <th className="px-2 py-2 font-medium">逻辑模型</th>
              <th className="px-2 py-2 font-medium">止步/完成于</th>
              <th className="px-2 py-2 font-medium">实际通道</th>
              <th className="px-2 py-2 font-medium">状态</th>
              <th className="px-2 py-2 font-medium text-right">TTFT</th>
              <th className="px-2 py-2 font-medium text-right">总耗时</th>
              <th className="px-2 py-2 font-medium text-right">Tokens</th>
              <th className="px-4 py-2 font-medium text-right">费用</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((e) => (
              <tr
                key={`${e.traceId}-${e.timestamp}`}
                onClick={() => setSelected(e)}
                className="border-t border-line cursor-pointer hover:bg-elevated/60 transition-colors animate-slide-in"
              >
                <td className="px-4 py-2 text-muted tnum font-mono text-[12px]">{fmtTime(e.timestamp)}</td>
                <td className="px-2 py-2 font-mono text-[12px]">{e.traceId.slice(0, 14)}</td>
                <td className="px-2 py-2 font-mono text-[12px]">{e.logicalModel}</td>
                <td className="px-2 py-2">
                  <StageBadge e={e} />
                </td>
                <td className="px-2 py-2 font-mono text-[12px] text-muted">{e.actualChannel}</td>
                <td className="px-2 py-2">
                  <div className="flex items-center gap-1.5">
                    <StatusBadge status={e.httpStatus} />
                    {e.cacheHit && <Badge tone="ok">HIT</Badge>}
                    {e.streamMode && <Badge>SSE</Badge>}
                  </div>
                </td>
                <td className="px-2 py-2 text-right tnum text-muted">{fmtMs(e.ttftMs)}</td>
                <td className="px-2 py-2 text-right tnum">{fmtMs(e.totalLatencyMs)}</td>
                <td className="px-2 py-2 text-right tnum text-muted">
                  {e.promptTokens}/{e.completionTokens}
                </td>
                <td className="px-4 py-2 text-right tnum font-mono text-[12px] text-muted">{fmtUsd(e.costAmount, 6)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {rows.length === 0 && <Empty title="没有匹配的调用" hint="调整筛选条件，或去 Playground 发送请求" />}
      </div>

      <Sheet open={!!selected} onOpenChange={(o) => !o && setSelected(null)} title="调用详情" description={selected?.traceId}>
        {selected && <EventDetail e={selected} />}
      </Sheet>
    </Card>
  )
}

function EventDetail({ e }: { e: LlmCallEvent }) {
  const ok = e.httpStatus >= 200 && e.httpStatus < 300
  const fields: [string, React.ReactNode][] = [
    ['时间', new Date(e.timestamp).toLocaleString('zh-CN', { hour12: false })],
    ['租户', e.tenantId ?? '—'],
    ['逻辑模型', <span className="font-mono">{e.logicalModel}</span>],
    ['实际通道', <span className="font-mono">{e.actualChannel}</span>],
    ['链路阶段', <StageBadge e={e} />],
    ['HTTP', <StatusBadge status={e.httpStatus} />],
    ['模式', e.streamMode ? 'SSE 流式' : '非流式'],
    ['TTFT', fmtMs(e.ttftMs)],
    ['总耗时', fmtMs(e.totalLatencyMs)],
    ['Tokens (in/out)', `${e.promptTokens} / ${e.completionTokens}`],
    ['费用', <span className="font-mono">{fmtUsd(e.costAmount, 6)}</span>],
    ['缓存', e.cacheHit ? 'HIT' : 'MISS'],
  ]
  return (
    <div className="space-y-5">
      {!ok && (
        <div className="rounded-lg border border-bad/30 bg-bad/10 px-3 py-2.5">
          <div className="font-mono text-[12px] text-bad">{e.errorCode ?? 'ERROR'}</div>
          {e.errorMsg && <div className="mt-1 text-[12px] text-muted break-all">{e.errorMsg}</div>}
        </div>
      )}
      <dl className="grid grid-cols-[120px_1fr] gap-y-2.5 text-[13px]">
        {fields.map(([k, v]) => (
          <div key={k} className="contents">
            <dt className="text-subtle">{k}</dt>
            <dd>{v}</dd>
          </div>
        ))}
      </dl>
      <div>
        <div className="label mb-2">原始事件</div>
        <pre className="rounded-lg border border-line bg-bg p-3 text-[12px] font-mono text-muted overflow-x-auto">{JSON.stringify(e, null, 2)}</pre>
      </div>
    </div>
  )
}
