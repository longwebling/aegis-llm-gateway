import { Check, Copy, Pause, Play, RotateCcw, Search } from 'lucide-react'
import { useMemo, useRef, useState } from 'react'
import { StageBadge, StatusBadge } from '@/components/EventBits'
import { Badge, Button, Card, Empty } from '@/components/ui/primitives'
import { Select } from '@/components/ui/select'
import { Sheet } from '@/components/ui/sheet'
import { fmtMs, fmtTime, fmtUsd, STAGE_META } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import type { LlmCallEvent, Stage } from '@/lib/types'
import { cn } from '@/lib/utils'

const STAGES = Object.keys(STAGE_META) as Stage[]
type StatusFilter = 'all' | 'ok' | 'err'

const STATUS_OPTIONS = [
  { value: 'all', label: '全部状态' },
  { value: 'ok', label: '仅成功 (2xx)' },
  { value: 'err', label: '仅失败 / 拦截' },
]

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

  const hasFilters = stages.size > 0 || status !== 'all' || q.trim().length > 0

  const toggleStage = (s: Stage) =>
    setStages((cur) => {
      const n = new Set(cur)
      if (n.has(s)) n.delete(s)
      else n.add(s)
      return n
    })

  const clearFilters = () => {
    setStages(new Set())
    setStatus('all')
    setQ('')
  }

  return (
    <Card className="flex flex-col overflow-hidden">
      {/* Preline 数据表筛选工具栏 */}
      <div className="flex flex-wrap items-center gap-2.5 border-b border-line px-5 py-3.5">
        <div className="relative">
          <Search className="absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-subtle" />
          <input
            className="input pl-8 w-[248px]"
            placeholder="搜索 traceId / 模型 / 通道 / 错误码"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
        </div>

        <Select
          value={status}
          onValueChange={(v) => setStatus(v as StatusFilter)}
          options={STATUS_OPTIONS}
          className="w-[138px]"
        />

        <div className="flex flex-wrap items-center gap-1">
          {STAGES.map((s) => {
            const active = stages.has(s)
            return (
              <button
                key={s}
                type="button"
                onClick={() => toggleStage(s)}
                className={cn(
                  'inline-flex items-center gap-1.5 h-7 rounded-md border px-2.5 text-[12px] transition-colors focus-ring',
                  active
                    ? 'border-accent-soft/45 bg-accent/20 text-fg font-medium'
                    : 'border-line bg-bg/50 text-muted hover:border-line-strong hover:text-fg',
                )}
              >
                <span className="size-1.5 rounded-full" style={{ background: STAGE_META[s].color }} />
                {STAGE_META[s].label}
              </button>
            )
          })}
        </div>

        {hasFilters && (
          <Button size="sm" variant="ghost" onClick={clearFilters}>
            <RotateCcw /> 重置筛选
          </Button>
        )}

        <div className="ml-auto flex items-center gap-2.5">
          <span className="font-mono text-[12px] text-subtle tnum">
            {rows.length} / {source.length}
          </span>
          <Button size="sm" onClick={() => setPaused((p) => !p)} variant={paused ? 'primary' : 'default'}>
            {paused ? <Play /> : <Pause />} {paused ? '恢复推送' : '暂停流'}
          </Button>
        </div>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full text-[13px]">
          <thead>
            <tr className="table-head">
              <th className="px-5 py-2.5 font-medium">时间</th>
              <th className="px-3 py-2.5 font-medium">TraceId</th>
              <th className="px-3 py-2.5 font-medium">逻辑模型</th>
              <th className="px-3 py-2.5 font-medium">止步 / 完成于</th>
              <th className="px-3 py-2.5 font-medium">实际通道</th>
              <th className="px-3 py-2.5 font-medium">状态</th>
              <th className="px-3 py-2.5 font-medium text-right">TTFT</th>
              <th className="px-3 py-2.5 font-medium text-right">总耗时</th>
              <th className="px-3 py-2.5 font-medium text-right">Tokens</th>
              <th className="px-5 py-2.5 font-medium text-right">费用</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-line/80">
            {rows.map((e) => (
              <tr
                key={`${e.traceId}-${e.timestamp}`}
                onClick={() => setSelected(e)}
                className="cursor-pointer hover:bg-elevated/45 transition-colors animate-slide-in"
              >
                <td className="px-5 py-2.5 text-muted tnum font-mono text-[12px] whitespace-nowrap">{fmtTime(e.timestamp)}</td>
                <td className="px-3 py-2.5 font-mono text-[12px] text-fg">{e.traceId.slice(0, 14)}</td>
                <td className="px-3 py-2.5 font-mono text-[12px] text-fg">{e.logicalModel}</td>
                <td className="px-3 py-2.5">
                  <StageBadge e={e} />
                </td>
                <td className="px-3 py-2.5 font-mono text-[12px] text-muted">{e.actualChannel}</td>
                <td className="px-3 py-2.5">
                  <div className="flex items-center gap-1.5">
                    <StatusBadge status={e.httpStatus} />
                    {e.cacheHit && <Badge tone="ok">HIT</Badge>}
                    {e.streamMode && <Badge>SSE</Badge>}
                  </div>
                </td>
                <td className="px-3 py-2.5 text-right font-mono tnum text-[12px] text-muted">{fmtMs(e.ttftMs)}</td>
                <td className="px-3 py-2.5 text-right font-mono tnum text-[12px] text-fg">{fmtMs(e.totalLatencyMs)}</td>
                <td className="px-3 py-2.5 text-right font-mono tnum text-[12px] text-muted">
                  {e.promptTokens}/{e.completionTokens}
                </td>
                <td className="px-5 py-2.5 text-right font-mono tnum text-[12px] text-muted">{fmtUsd(e.costAmount, 6)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {rows.length === 0 && <Empty title="没有匹配的调用记录" hint="调整筛选条件，或前往 Playground 发送请求" />}
      </div>

      <Sheet open={!!selected} onOpenChange={(o) => !o && setSelected(null)} title="调用详情" description={selected?.traceId}>
        {selected && <EventDetail e={selected} />}
      </Sheet>
    </Card>
  )
}

function EventDetail({ e }: { e: LlmCallEvent }) {
  const [copied, setCopied] = useState(false)
  const ok = e.httpStatus >= 200 && e.httpStatus < 300
  const copyTrace = () => {
    navigator.clipboard?.writeText(e.traceId).then(() => {
      setCopied(true)
      setTimeout(() => setCopied(false), 1500)
    })
  }
  const fields: [string, React.ReactNode][] = [
    ['时间', <span className="font-mono text-[12.5px]">{new Date(e.timestamp).toLocaleString('zh-CN', { hour12: false })}</span>],
    ['租户 ID', <span className="font-mono text-[12.5px]">{e.tenantId ?? '—'}</span>],
    ['逻辑模型', <span className="font-mono text-[12.5px]">{e.logicalModel}</span>],
    ['实际通道', <span className="font-mono text-[12.5px]">{e.actualChannel}</span>],
    ['链路阶段', <StageBadge e={e} />],
    ['HTTP 状态', <StatusBadge status={e.httpStatus} />],
    ['传输模式', e.streamMode ? 'SSE 流式' : '非流式'],
    ['首字延迟 (TTFT)', <span className="font-mono text-[12.5px]">{fmtMs(e.ttftMs)}</span>],
    ['总耗时', <span className="font-mono text-[12.5px]">{fmtMs(e.totalLatencyMs)}</span>],
    ['Tokens (in / out)', <span className="font-mono text-[12.5px]">{`${e.promptTokens} / ${e.completionTokens}`}</span>],
    ['估算费用', <span className="font-mono text-[12.5px]">{fmtUsd(e.costAmount, 6)}</span>],
    ['语义缓存', <Badge tone={e.cacheHit ? 'ok' : 'neutral'}>{e.cacheHit ? 'HIT' : 'MISS'}</Badge>],
  ]

  return (
    <div className="space-y-5">
      {!ok && (
        <div className="rounded-md border border-bad/30 bg-bad/10 px-3.5 py-3">
          <div className="font-mono text-[12px] font-medium text-bad">{e.errorCode ?? 'ERROR'}</div>
          {e.errorMsg && <div className="mt-1 text-[12px] text-muted break-all leading-relaxed">{e.errorMsg}</div>}
        </div>
      )}

      <div className="flex items-center justify-between rounded-md border border-line bg-bg px-3 py-2">
        <span className="font-mono text-[12px] text-muted truncate">{e.traceId}</span>
        <Button size="sm" variant="ghost" onClick={copyTrace}>
          {copied ? <Check className="text-accent-soft" /> : <Copy />} {copied ? '已复制' : '复制 TraceId'}
        </Button>
      </div>

      <dl className="divide-y divide-line/60 text-[13px]">
        {fields.map(([k, v]) => (
          <div key={k} className="grid grid-cols-[132px_1fr] items-center py-2.5">
            <dt className="text-subtle text-[12.5px]">{k}</dt>
            <dd className="text-fg">{v}</dd>
          </div>
        ))}
      </dl>

      <div>
        <div className="label mb-2">原始事件载荷</div>
        <pre className="rounded-md border border-line bg-bg p-3.5 text-[12px] font-mono leading-relaxed text-muted overflow-x-auto">
          {JSON.stringify(e, null, 2)}
        </pre>
      </div>
    </div>
  )
}
