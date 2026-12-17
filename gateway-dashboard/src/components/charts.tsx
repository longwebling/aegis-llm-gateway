import { Area, AreaChart, CartesianGrid, Cell, Line, LineChart, Pie, PieChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { fmtMs, STAGE_META } from '@/lib/format'
import type { Stage, TimeSeries } from '@/lib/types'

const C = {
  grid: '#1a1b1e',
  accent: '#7c86f0',
  ok: '#4cb782',
  bad: '#eb5757',
  warn: '#f2c94c',
  info: '#4ea7fc',
  muted: '#8a8f98',
}

const hhmm = (ms: number) => new Date(ms).toLocaleTimeString('zh-CN', { hour12: false, hour: '2-digit', minute: '2-digit' })
const hhmmss = (ms: number) => new Date(ms).toLocaleTimeString('zh-CN', { hour12: false })

function toRows(ts?: TimeSeries) {
  if (!ts) return []
  return ts.timestamps.map((t, i) => ({
    t,
    rps: ts.rps[i],
    success: ts.success[i],
    errors: Math.max(0, ts.errors[i] - ts.blocked[i]),
    blocked: ts.blocked[i],
    cacheHits: ts.cacheHits[i],
    p50: ts.p50LatencyMs[i] || null,
    p95: ts.p95LatencyMs[i] || null,
    ttft: ts.avgTtftMs[i] || null,
  }))
}

function ChartTooltip({
  active,
  payload,
  label,
  unit,
}: {
  active?: boolean
  payload?: { name: string; value: number; color: string }[]
  label?: number
  unit?: 'ms' | 'n'
}) {
  if (!active || !payload?.length) return null
  return (
    <div className="rounded-lg border border-line bg-elevated/95 px-3 py-2 text-[12px] shadow-xl backdrop-blur">
      <div className="mb-1 text-subtle font-mono">{label ? hhmmss(label) : ''}</div>
      {payload.map((p) => (
        <div key={p.name} className="flex items-center gap-2">
          <span className="size-2 rounded-full" style={{ background: p.color }} />
          <span className="text-muted">{p.name}</span>
          <span className="ml-auto pl-4 tnum font-medium text-fg">{unit === 'ms' ? fmtMs(p.value) : p.value}</span>
        </div>
      ))}
    </div>
  )
}

const axisProps = {
  axisLine: false,
  tickLine: false,
  tickMargin: 8,
  minTickGap: 40,
} as const

/** 吞吐：成功 / 本地拦截 / 上游失败 独立面积曲线（避免 0 值堆叠线覆盖成功蓝线） */
export function ThroughputChart({ data, height = 220 }: { data?: TimeSeries; height?: number }) {
  const rows = toRows(data)
  const hasBlocked = rows.some((r) => r.blocked > 0)
  const hasErrors = rows.some((r) => r.errors > 0)
  return (
    <ResponsiveContainer width="100%" height={height}>
      <AreaChart data={rows} margin={{ top: 8, right: 8, left: -18, bottom: 0 }}>
        <defs>
          <linearGradient id="gSuccess" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.accent} stopOpacity={0.45} />
            <stop offset="1" stopColor={C.accent} stopOpacity={0} />
          </linearGradient>
          <linearGradient id="gBad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.bad} stopOpacity={0.4} />
            <stop offset="1" stopColor={C.bad} stopOpacity={0} />
          </linearGradient>
          <linearGradient id="gWarn" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.warn} stopOpacity={0.35} />
            <stop offset="1" stopColor={C.warn} stopOpacity={0} />
          </linearGradient>
        </defs>
        <CartesianGrid vertical={false} stroke={C.grid} />
        <XAxis dataKey="t" tickFormatter={hhmm} {...axisProps} />
        <YAxis allowDecimals={false} {...axisProps} width={44} />
        <Tooltip content={<ChartTooltip unit="n" />} />
        <Area
          type="monotone"
          dataKey="success"
          name="成功"
          stroke={C.accent}
          strokeWidth={1.8}
          fill="url(#gSuccess)"
          activeDot={{ r: 3.5 }}
          isAnimationActive={false}
        />
        <Area
          type="monotone"
          dataKey="blocked"
          name="本地拦截"
          stroke={C.warn}
          strokeWidth={hasBlocked ? 1.5 : 0}
          fill={hasBlocked ? 'url(#gWarn)' : 'none'}
          activeDot={hasBlocked ? { r: 3 } : false}
          isAnimationActive={false}
        />
        <Area
          type="monotone"
          dataKey="errors"
          name="上游失败"
          stroke={C.bad}
          strokeWidth={hasErrors ? 1.5 : 0}
          fill={hasErrors ? 'url(#gBad)' : 'none'}
          activeDot={hasErrors ? { r: 3 } : false}
          isAnimationActive={false}
        />
      </AreaChart>
    </ResponsiveContainer>
  )
}

/** 延迟：P50 / P95 + SLO 阈值线 */
export function LatencyChart({ data, slo = 800, height = 220 }: { data?: TimeSeries; slo?: number; height?: number }) {
  const rows = toRows(data)
  return (
    <ResponsiveContainer width="100%" height={height}>
      <LineChart data={rows} margin={{ top: 8, right: 8, left: -10, bottom: 0 }}>
        <CartesianGrid vertical={false} stroke={C.grid} />
        <XAxis dataKey="t" tickFormatter={hhmm} {...axisProps} />
        <YAxis tickFormatter={(v) => fmtMs(v)} {...axisProps} width={52} />
        <Tooltip content={<ChartTooltip unit="ms" />} />
        <ReferenceLine
          y={slo}
          stroke={C.bad}
          strokeDasharray="5 4"
          strokeOpacity={0.7}
          label={{ value: `SLO ${slo}ms`, position: 'insideTopRight', fill: C.bad, fontSize: 12 }}
        />
        <Line type="monotone" dataKey="p95" name="P95" stroke={C.warn} strokeWidth={1.6} dot={false} connectNulls isAnimationActive={false} />
        <Line type="monotone" dataKey="p50" name="P50" stroke={C.info} strokeWidth={1.6} dot={false} connectNulls isAnimationActive={false} />
        <Line type="monotone" dataKey="ttft" name="TTFT" stroke={C.ok} strokeWidth={1.2} strokeDasharray="3 3" dot={false} connectNulls isAnimationActive={false} />
      </LineChart>
    </ResponsiveContainer>
  )
}

/** 拦截分布环形图 */
export function BlockedDonut({ data, size = 168 }: { data?: Partial<Record<Stage, number>>; size?: number }) {
  const rows = Object.entries(data ?? {})
    .map(([k, v]) => ({ stage: k as Stage, value: v ?? 0 }))
    .filter((r) => r.value > 0)
  const total = rows.reduce((s, r) => s + r.value, 0)
  const all = (Object.keys(data ?? {}) as Stage[]).map((s) => ({ stage: s, value: data?.[s] ?? 0 }))

  return (
    <div className="flex items-center gap-5">
      <div className="relative shrink-0" style={{ width: size, height: size }}>
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie
              data={total ? rows : [{ stage: 'NONE', value: 1 }]}
              dataKey="value"
              innerRadius={size * 0.36}
              outerRadius={size * 0.48}
              paddingAngle={total && rows.length > 1 ? 3 : 0}
              stroke="none"
              isAnimationActive={false}
            >
              {(total ? rows : [{ stage: 'NONE' as const, value: 1 }]).map((r) => (
                <Cell key={r.stage} fill={r.stage === 'NONE' ? '#1f2023' : STAGE_META[r.stage as Stage].color} />
              ))}
            </Pie>
          </PieChart>
        </ResponsiveContainer>
        <div className="absolute inset-0 flex flex-col items-center justify-center">
          <div className="text-[22px] font-semibold tnum">{total}</div>
          <div className="text-[12px] text-subtle">次拦截</div>
        </div>
      </div>
      <div className="flex-1 space-y-2 min-w-0">
        {all.map((r) => (
          <div key={r.stage} className="flex items-center gap-2 text-[12px]">
            <span className="size-2 rounded-sm shrink-0" style={{ background: STAGE_META[r.stage].color }} />
            <span className="text-muted truncate">{STAGE_META[r.stage].label}</span>
            <span className="ml-auto tnum text-fg">{r.value}</span>
            <span className="w-10 text-right tnum text-subtle">{total ? Math.round((r.value / total) * 100) : 0}%</span>
          </div>
        ))}
      </div>
    </div>
  )
}

/** 微型趋势线 */
export function Sparkline({ values, color = C.accent, height = 28 }: { values: number[]; color?: string; height?: number }) {
  const rows = values.map((v, i) => ({ i, v }))
  return (
    <ResponsiveContainer width="100%" height={height}>
      <AreaChart data={rows} margin={{ top: 2, right: 0, left: 0, bottom: 0 }}>
        <defs>
          <linearGradient id={`spark-${color.slice(1)}`} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={color} stopOpacity={0.3} />
            <stop offset="1" stopColor={color} stopOpacity={0} />
          </linearGradient>
        </defs>
        <Area type="monotone" dataKey="v" stroke={color} strokeWidth={1.3} fill={`url(#spark-${color.slice(1)})`} isAnimationActive={false} />
      </AreaChart>
    </ResponsiveContainer>
  )
}

export const CHART_COLORS = C
