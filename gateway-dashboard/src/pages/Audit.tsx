import { Pause, Play, Search } from 'lucide-react'
import { useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { CallTable } from '@/components/EventBits'
import { Button } from '@/components/ui/primitives'
import { Select } from '@/components/ui/select'
import { filterCalls, stages, type StatusFilter } from '@/lib/events'
import { STAGE_META } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import type { LlmCallEvent } from '@/lib/types'

const options = [
  { value: 'all', label: '全部状态' },
  { value: 'ok', label: '仅成功' },
  { value: 'err', label: '失败或拦截' },
]

export default function Audit() {
  const { events, history, generation } = useLiveEvents()
  const [params, setParams] = useSearchParams()
  const [snapshot, setSnapshot] = useState<{ rows: LlmCallEvent[]; generation: number }>()
  const paused = snapshot?.generation === generation
  const source = paused ? snapshot.rows : events
  const selected = stages.filter((stage) => params.getAll('stage').includes(stage))
  const [status, setStatus] = useState<StatusFilter>('all')
  const [q, setQ] = useState('')
  const filtered = !!(selected.length || status !== 'all' || q.trim())
  const rows = filterCalls(source, selected, status, q)

  return (
    <>
      <div className="page-title">
        <h1 tabIndex={-1} data-focus-fallback>
          调用审计
        </h1>
        <div className="inline-flex items-center gap-4">
          <span className="text-muted tnum text-[13px]">
            {paused ? '已暂停' : '最近调用'} {rows.length} / {source.length} 条
          </span>
          <Button onClick={() => setSnapshot(paused ? undefined : { rows: events, generation })}>
            {paused ? (
              <>
                <Play />
                继续接收
              </>
            ) : (
              <>
                <Pause />
                暂停列表
              </>
            )}
          </Button>
        </div>
      </div>
      <div className="filters">
        <div className="flex flex-wrap gap-3">
          <label className="search">
            <Search size={16} />
            <input
              type="search"
              aria-label="搜索调用"
              placeholder="搜索 Trace ID、模型、通道、错误码或状态码"
              value={q}
              onChange={(e) => setQ(e.target.value)}
            />
          </label>
          <Select
            label="调用状态"
            value={status}
            onValueChange={(v) => setStatus(v as StatusFilter)}
            options={options}
            className="w-36"
          />
          {filtered && (
            <Button
              variant="ghost"
              onClick={() => {
                setQ('')
                setStatus('all')
                setParams({}, { replace: true })
              }}
            >
              清除筛选
            </Button>
          )}
        </div>
        <div className="choices" role="group" aria-label="结束阶段">
          <button aria-pressed={!selected.length} onClick={() => setParams({}, { replace: true })}>
            全部阶段
          </button>
          {stages.map((stage) => {
            const active = selected.includes(stage)
            return (
              <button
                key={stage}
                aria-pressed={active}
                onClick={() =>
                  setParams(
                    { stage: active ? selected.filter((s) => s !== stage) : [...selected, stage] },
                    { replace: true },
                  )
                }
              >
                {STAGE_META[stage].label}
              </button>
            )
          })}
        </div>
      </div>
      <p className="text-muted text-[13px] py-3">
        {paused ? '列表已冻结，继续接收后将显示最新记录。' : '仅筛选已加载的调用，最多保留最近 200 条。'}
        {history === 'error' && ' 历史记录加载失败。'}
      </p>
      <CallTable key={generation + params.toString()} rows={rows} filtered={filtered} />
    </>
  )
}
