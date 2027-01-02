import { ArrowUpRight, Check, Copy } from 'lucide-react'
import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Badge, Button, Empty } from '@/components/ui/primitives'
import { Sheet } from '@/components/ui/sheet'
import { eventId, outcome } from '@/lib/events'
import { fmtMs, fmtTime, fmtUsd, STAGE_META } from '@/lib/format'
import type { LlmCallEvent } from '@/lib/types'
import { useLiveEvents } from '@/lib/live-events'

export function StatusBadge({ event }: { event: LlmCallEvent }) {
  const result = outcome(event)
  const interrupted = result.tone !== 'ok' && event.httpStatus >= 200 && event.httpStatus < 300
  return (
    <span className={'http ' + result.tone} title={result.label} aria-label={event.httpStatus + ' ' + result.label}>
      {event.httpStatus}
      {interrupted && <span className="text-[11px]"> 异常</span>}
    </span>
  )
}

function StageBadge({ e }: { e: LlmCallEvent }) {
  return <span>{STAGE_META[e.stage]?.label ?? e.stage}</span>
}

export function CallTable({
  rows,
  compact = false,
  onSelect,
  filtered = false,
}: {
  rows: LlmCallEvent[]
  compact?: boolean
  filtered?: boolean
  onSelect?: (event: LlmCallEvent | null) => void
}) {
  const { status, history } = useLiveEvents()
  const [selected, setSelected] = useState<LlmCallEvent | null>(null)
  const trigger = useRef<HTMLElement | null>(null)
  function choose(e: LlmCallEvent | null, button?: HTMLElement) {
    if (button) trigger.current = button
    setSelected(e)
    onSelect?.(e)
  }
  return (
    <>
      {rows.length ? (
        <table className={'data-table calls ' + (compact ? 'recent' : 'audit')}>
          <thead>
            <tr>
              <th>时间</th>
              <th>状态</th>
              <th>模型</th>
              <th className="stage">结束阶段</th>
              <th className="channel">实际通道</th>
              <th className="trace">Trace ID</th>
              {!compact && (
                <>
                  <th className="num extra">Token 入 / 出</th>
                  <th className="num extra">费用</th>
                  <th className="num ttft">TTFT</th>
                </>
              )}
              <th className="num">耗时</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((e) => (
              <tr key={eventId(e)} className={selected && eventId(selected) === eventId(e) ? 'selected' : ''}>
                <td>
                  <button
                    type="button"
                    aria-label={'查看调用 ' + fmtTime(e.timestamp) + ' ' + e.traceId + ' ' + outcome(e).label}
                    onClick={(ev) => choose(e, ev.currentTarget)}
                  >
                    {fmtTime(e.timestamp)}
                  </button>
                </td>
                <td>
                  <StatusBadge event={e} />
                </td>
                <td title={e.logicalModel}>
                  {e.logicalModel || '—'}
                  {!compact && e.streamMode && <small className="stream-mark">SSE</small>}
                </td>
                <td className="stage">
                  {e.cacheHit ? (
                    '缓存命中'
                  ) : e.errorCode === 'MID_STREAM_ERROR' || e.errorCode === 'CLIENT_CANCELLED' ? (
                    outcome(e).label
                  ) : (
                    <StageBadge e={e} />
                  )}
                </td>
                <td className="channel" title={e.actualChannel}>
                  {e.actualChannel || '—'}
                </td>
                <td className="trace font-mono" title={e.traceId}>
                  {e.traceId?.slice(0, 12)}
                </td>
                {!compact && (
                  <>
                    <td className="num extra">
                      {e.promptTokens} / {e.completionTokens}
                    </td>
                    <td className="num extra">{fmtUsd(e.costAmount, 6)}</td>
                    <td className="num ttft">{fmtMs(e.ttftMs)}</td>
                  </>
                )}
                <td className="num">{fmtMs(e.totalLatencyMs)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <Empty
          title={
            filtered
              ? '没有匹配的调用'
              : history === 'loading'
                ? '正在读取最近调用…'
                : history === 'error'
                  ? '最近调用读取失败'
                  : '暂无调用'
          }
          hint={filtered ? '请调整筛选条件' : status === 'live' ? '可在 Playground 发送测试请求' : '正在等待网关连接'}
        />
      )}
      <Sheet
        open={!!selected}
        onOpenChange={(v) => {
          if (!v) choose(null)
        }}
        title="调用详情"
        returnTo={trigger.current}
        description={selected ? fmtTime(selected.timestamp) + ' · ' + selected.logicalModel : ''}
      >
        {selected && <EventDetail e={selected} onLeave={() => choose(null)} />}
      </Sheet>
    </>
  )
}

export function EventDetail({ e, onLeave }: { e: LlmCallEvent; onLeave: () => void }) {
  const [copied, setCopied] = useState(false)
  const result = outcome(e)
  const [copyError, setCopyError] = useState(false)
  const copyTrace = () => {
    setCopyError(false)
    if (!navigator.clipboard) return setCopyError(true)
    navigator.clipboard
      .writeText(e.traceId)
      .then(() => {
        setCopied(true)
        setTimeout(() => setCopied(false), 1500)
      })
      .catch(() => setCopyError(true))
  }
  const fields: [string, React.ReactNode][] = [
    [
      '时间',
      <span className="font-mono text-[12.5px]">
        {new Date(e.timestamp).toLocaleString('zh-CN', { hour12: false })}
      </span>,
    ],
    ['租户 ID', <span className="font-mono text-[12.5px]">{e.tenantId ?? '—'}</span>],
    ['逻辑模型', <span className="font-mono text-[12.5px]">{e.logicalModel}</span>],
    ['实际通道', <span className="font-mono text-[12.5px]">{e.actualChannel || '—'}</span>],
    ['链路阶段', <StageBadge e={e} />],
    ['HTTP 状态', <StatusBadge event={e} />],
    ['传输模式', e.streamMode ? 'SSE 流式' : '非流式'],
    ['首字延迟 (TTFT)', <span className="font-mono text-[12.5px]">{fmtMs(e.ttftMs)}</span>],
    ['总耗时', <span className="font-mono text-[12.5px]">{fmtMs(e.totalLatencyMs)}</span>],
    [
      'Tokens (in / out)',
      <span className="font-mono text-[12.5px]">{`${e.promptTokens} / ${e.completionTokens}`}</span>,
    ],
    ['估算费用', <span className="font-mono text-[12.5px]">{fmtUsd(e.costAmount, 6)}</span>],
    ['语义缓存', <Badge tone={e.cacheHit ? 'ok' : 'neutral'}>{e.cacheHit ? 'HIT' : 'MISS'}</Badge>],
  ]

  return (
    <div className="space-y-5">
      <Link className="text-link" to={'/audit?stage=' + e.stage} onClick={onLeave}>
        查看同阶段调用 <ArrowUpRight />
      </Link>
      {result.tone !== 'ok' && (
        <div className="rounded-md border border-line bg-elevated px-3.5 py-3">
          <div className="font-mono text-[12px] font-medium text-fg break-all">
            {result.label} {e.errorCode}
          </div>
          {e.errorMsg && <div className="mt-1 text-[12px] text-muted break-all leading-relaxed">{e.errorMsg}</div>}
        </div>
      )}

      <div className="flex items-center justify-between rounded-md border border-line bg-bg px-3 py-2">
        <span className="font-mono text-[12px] text-muted break-all">{e.traceId}</span>
        <Button size="sm" variant="ghost" onClick={copyTrace}>
          {copied ? <Check className="text-accent-soft" /> : <Copy />} {copied ? '已复制' : '复制 TraceId'}
        </Button>
      </div>

      {copyError && <p role="alert">复制失败，请手动选择请求标识。</p>}
      <dl className="divide-y divide-line/60 text-[13px]">
        {fields.map(([k, v]) => (
          <div key={k} className="grid grid-cols-[108px_minmax(0,1fr)] items-center py-2.5">
            <dt className="text-subtle text-[12.5px]">{k}</dt>
            <dd className="text-fg break-all">{v}</dd>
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
