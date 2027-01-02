import {
  Area,
  AreaChart,
  CartesianGrid,
  Cell,
  Line,
  LineChart,
  Pie,
  PieChart,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts'
import { fmtMs, STAGE_META } from '@/lib/format'
import type { Stage, TimeSeries } from '@/lib/types'

const C = {
  grid: '#293237',
  accent: '#60d6b4',
  ok: '#2dd4bf',
  bad: '#f37e79',
  warn: '#f1b469',
  info: '#84b4ef',
  muted: '#858886',
}

const hhmm = (ms: number) =>
  new Date(ms).toLocaleTimeString('zh-CN', { hour12: false, hour: '2-digit', minute: '2-digit' })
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
    <div className="rounded-md border border-line-strong bg-panel/95 px-3 py-2 text-[12px] shadow-[0_10px_28px_rgba(0,0,0,0.5)] backdrop-blur">
      <div className="mb-1.5 text-subtle font-mono text-[11px]">{label ? hhmmss(label) : ''}</div>
      <div className="space-y-1">
        {payload.map((p) => (
          <div key={p.name} className="flex items-center gap-2">
            <span className="size-1.5 rounded-full" style={{ background: p.color }} />
            <span className="text-muted">{p.name}</span>
            <span className="ml-auto pl-4 font-mono tnum font-medium text-fg">
              {unit === 'ms' ? fmtMs(p.value) : p.value}
            </span>
          </div>
        ))}
      </div>
    </div>
  )
}

const axisProps = {
  axisLine: false,
  tickLine: false,
  tickMargin: 8,
  minTickGap: 42,
} as const

/** 吞吐：成功 / 本地拦截 / 上游失败 独立面积曲线 */
export function ThroughputChart({ data, height = 220 }: { data?: TimeSeries; height?: number | '100%' }) {
  const rows = toRows(data)
  const hasBlocked = rows.some((r) => r.blocked > 0)
  const hasErrors = rows.some((r) => r.errors > 0)
  return (
    <ResponsiveContainer width="100%" height={height}>
      <AreaChart syncId="overview" data={rows} margin={{ top: 8, right: 10, left: 0, bottom: 0 }}>
        <defs>
          <linearGradient id="gSuccess" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.accent} stopOpacity={0.14} />
            <stop offset="1" stopColor={C.accent} stopOpacity={0} />
          </linearGradient>
          <linearGradient id="gBad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.bad} stopOpacity={0.14} />
            <stop offset="1" stopColor={C.bad} stopOpacity={0} />
          </linearGradient>
          <linearGradient id="gWarn" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={C.warn} stopOpacity={0.28} />
            <stop offset="1" stopColor={C.warn} stopOpacity={0} />
          </linearGradient>
        </defs>
        <CartesianGrid vertical={false} stroke={C.grid} />
        <XAxis dataKey="t" tickFormatter={hhmm} {...axisProps} />
        <YAxis allowDecimals={false} {...axisProps} width={56} />
        <Tooltip content={<ChartTooltip unit="n" />} />
        <Area
          type="linear"
          dataKey="success"
          name="成功"
          stroke={C.accent}
          strokeWidth={1.75}
          fill="url(#gSuccess)"
          activeDot={{ r: 3.5 }}
          isAnimationActive={false}
        />
        <Area
          type="linear"
          dataKey="blocked"
          name="本地拦截"
          stroke={C.warn}
          strokeWidth={hasBlocked ? 1.5 : 0}
          fill={hasBlocked ? 'url(#gWarn)' : 'none'}
          activeDot={hasBlocked ? { r: 3 } : false}
          isAnimationActive={false}
        />
        <Area
          type="linear"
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
export function LatencyChart({
  data,
  slo = 800,
  height = 220,
}: {
  data?: TimeSeries
  slo?: number
  height?: number | '100%'
}) {
  const rows = toRows(data)
  const marker = (key: 'p50' | 'p95' | 'ttft') =>
    rows.filter((row) => row[key] != null).length <= 12 ? { r: 2 } : false
  return (
    <ResponsiveContainer width="100%" height={height}>
      <LineChart syncId="overview" data={rows} margin={{ top: 8, right: 10, left: 0, bottom: 0 }}>
        <CartesianGrid vertical={false} stroke={C.grid} />
        <XAxis dataKey="t" tickFormatter={hhmm} {...axisProps} />
        <YAxis tickFormatter={(v) => fmtMs(v)} {...axisProps} width={56} />
        <Tooltip content={<ChartTooltip unit="ms" />} />
        <ReferenceLine ifOverflow="extendDomain" y={slo} stroke={C.bad} strokeDasharray="4 4" strokeOpacity={0.4} />
        <Line
          type="linear"
          dataKey="p95"
          name="P95"
          stroke={C.warn}
          strokeWidth={1.6}
          dot={marker('p95')}
          isAnimationActive={false}
        />
        <Line
          type="linear"
          dataKey="p50"
          name="P50"
          stroke={C.info}
          strokeWidth={1.6}
          dot={marker('p50')}
          isAnimationActive={false}
        />
        <Line
          type="linear"
          dataKey="ttft"
          name="TTFT"
          stroke={C.accent}
          strokeWidth={1.3}
          strokeDasharray="3 3"
          dot={marker('ttft')}
          isAnimationActive={false}
        />
      </LineChart>
    </ResponsiveContainer>
  )
}

/** 拦截分布环形图（宽敞版：彻底避免中文治理层标签被截断） */
export function BlockedDonut({ data, size = 148 }: { data?: Partial<Record<Stage, number>>; size?: number }) {
  const rows = Object.entries(data ?? {})
    .map(([k, v]) => ({ stage: k as Stage, value: v ?? 0 }))
    .filter((r) => r.value > 0)
  const total = rows.reduce((s, r) => s + r.value, 0)
  const all = (Object.keys(data ?? {}) as Stage[]).map((s) => ({ stage: s, value: data?.[s] ?? 0 }))

  return (
    <div className="flex flex-col sm:flex-row items-center gap-6">
      <div className="relative shrink-0" style={{ width: size, height: size }}>
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie
              data={total ? rows : [{ stage: 'NONE', value: 1 }]}
              dataKey="value"
              innerRadius={size * 0.37}
              outerRadius={size * 0.48}
              paddingAngle={total && rows.length > 1 ? 2.5 : 0}
              stroke="none"
              isAnimationActive={false}
            >
              {(total ? rows : [{ stage: 'NONE' as const, value: 1 }]).map((r) => (
                <Cell key={r.stage} fill={r.stage === 'NONE' ? '#262826' : STAGE_META[r.stage as Stage].color} />
              ))}
            </Pie>
          </PieChart>
        </ResponsiveContainer>
        <div className="absolute inset-0 flex flex-col items-center justify-center">
          <div className="font-display text-[24px] font-semibold leading-none tracking-[-0.03em] tnum">{total}</div>
          <div className="mt-1 text-[11.5px] text-subtle">次拦截</div>
        </div>
      </div>

      <div className="flex-1 w-full divide-y divide-line/60 min-w-0">
        {all.map((r) => {
          const pct = total ? Math.round((r.value / total) * 100) : 0
          return (
            <div key={r.stage} className="flex items-center gap-2.5 py-1.5 text-[12.5px]">
              <span className="size-2 rounded-[2px] shrink-0" style={{ background: STAGE_META[r.stage].color }} />
              <span className="text-muted whitespace-nowrap">{STAGE_META[r.stage].label}</span>
              <span className="ml-auto font-mono tnum text-fg">{r.value}</span>
              <span className="w-11 text-right font-mono tnum text-[11.5px] text-subtle">{pct}%</span>
            </div>
          )
        })}
      </div>
    </div>
  )
}

/** 微型趋势线 */
export function Sparkline({
  values,
  color = C.accent,
  height = 26,
}: {
  values: number[]
  color?: string
  height?: number
}) {
  const rows = values.map((v, i) => ({ i, v }))
  return (
    <ResponsiveContainer width="100%" height={height}>
      <AreaChart data={rows} margin={{ top: 2, right: 0, left: 0, bottom: 0 }}>
        <defs>
          <linearGradient id={`spark-${color.slice(1)}`} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stopColor={color} stopOpacity={0.26} />
            <stop offset="1" stopColor={color} stopOpacity={0} />
          </linearGradient>
        </defs>
        <Area
          type="linear"
          dataKey="v"
          stroke={color}
          strokeWidth={1.35}
          fill={`url(#spark-${color.slice(1)})`}
          isAnimationActive={false}
        />
      </AreaChart>
    </ResponsiveContainer>
  )
}

export const CHART_COLORS = C
