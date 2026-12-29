import { Bar, BarChart, CartesianGrid, Cell, LabelList, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { LATENCY_BENCHMARK, SEMANTIC_CACHE_EVAL, THROUGHPUT_BENCHMARK } from '@/data/showcase-slides'

const KPI_HIGHLIGHTS = [
  {
    value: '17.5×',
    label: '预热语义缓存吞吐跃升',
    detail: '255.3 → 4,476.1 QPS · P50 降至 6 ms（-95.9%）',
  },
  {
    value: '+12 ms',
    label: '全治理链路 P50 额外开销',
    detail: '绕过缓存 148 vs 直连 136 ms · 三组均 100% 成功',
  },
  {
    value: '-46.8%',
    label: '同义改写估算费用降幅',
    detail: '命中 3/6 且 6/6 答对 · 反例绕过缓存 0/6 → 6/6',
  },
]

function formatMetricValue(v: number) {
  return v.toLocaleString('en-US', { maximumFractionDigits: 1 })
}

function BenchmarkTooltip({
  active,
  payload,
  label,
  unit,
}: {
  active?: boolean
  payload?: { name: string; value: number; color?: string; fill?: string }[]
  label?: string
  unit: string
}) {
  if (!active || !payload?.length) return null
  return (
    <div className="rounded-xl border border-[var(--dm-outline)] bg-[#212226]/95 px-3.5 py-2.5 text-[12px] shadow-2xl backdrop-blur">
      {label && <div className="mb-1.5 font-medium text-[var(--dm-fg)]">{label}</div>}
      <div className="space-y-1">
        {payload.map((entry) => (
          <div key={entry.name} className="flex items-center gap-2.5">
            <span className="size-2 rounded-full" style={{ background: entry.color ?? entry.fill ?? '#f8f9fc' }} />
            <span className="text-[var(--dm-muted)]">{entry.name}</span>
            <span className="ml-auto pl-4 font-mono tnum font-medium text-[var(--dm-fg)]">
              {formatMetricValue(entry.value)} {unit}
            </span>
          </div>
        ))}
      </div>
    </div>
  )
}

export function BenchmarkSlideView({
  eyebrow,
  title,
  summary,
}: {
  eyebrow: string
  title: string
  summary: string
}) {
  return (
    <div className="w-full max-w-[1260px] max-h-[calc(100vh-120px)] overflow-y-auto px-1 py-1 space-y-3.5">
      {/* 顶部标题 */}
      <div className="flex flex-col lg:flex-row lg:items-end justify-between gap-2.5">
        <div>
          <div className="text-[11.5px] font-medium uppercase tracking-[0.14em] text-[var(--dm-muted)]">{eyebrow}</div>
          <h1 className="mt-1 text-[clamp(1.6rem,2.4vw,2.2rem)] font-medium leading-[1.12] tracking-[-0.02em] text-[var(--dm-fg)]">
            {title}
          </h1>
        </div>
        <p className="max-w-[540px] text-[13.5px] leading-[1.55] text-[var(--dm-muted)] lg:text-right">{summary}</p>
      </div>

      {/* 三大核心收益指标 */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-3.5">
        {KPI_HIGHLIGHTS.map((k) => (
          <div
            key={k.label}
            className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] px-5 py-3.5"
          >
            <div className="text-[clamp(1.75rem,2.5vw,2.35rem)] font-medium leading-none tracking-[-0.03em] text-[var(--dm-fg)] tnum">
              {k.value}
            </div>
            <div className="mt-2 text-[14px] font-medium text-[var(--dm-fg)]">{k.label}</div>
            <div className="mt-0.5 text-[12.5px] text-[var(--dm-muted)] tnum">{k.detail}</div>
          </div>
        ))}
      </div>

      {/* 双列对比图表 */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-3.5">
        <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] px-5 py-4">
          <div className="flex items-baseline justify-between gap-2 mb-2">
            <div className="text-[14px] font-medium text-[var(--dm-fg)]">三组压测场景吞吐量对比</div>
            <div className="text-[11.5px] text-[var(--dm-muted)] font-mono">200 req/组 · QPS 越高越好</div>
          </div>
          <ResponsiveContainer width="100%" height={164}>
            <BarChart data={THROUGHPUT_BENCHMARK} margin={{ top: 20, right: 12, left: -2, bottom: 0 }} barSize={46}>
              <CartesianGrid vertical={false} stroke="rgba(230,234,240,0.06)" />
              <XAxis dataKey="short" axisLine={false} tickLine={false} tick={{ fill: '#b2bbc5', fontSize: 12 }} />
              <YAxis
                axisLine={false}
                tickLine={false}
                domain={[0, 5000]}
                tick={{ fill: '#6e7681', fontSize: 11.5 }}
              />
              <Tooltip content={<BenchmarkTooltip unit="QPS" />} cursor={{ fill: 'rgba(230,234,240,0.04)' }} />
              <Bar dataKey="qps" name="吞吐量" radius={[8, 8, 0, 0]} isAnimationActive={false}>
                {THROUGHPUT_BENCHMARK.map((item) => (
                  <Cell key={item.short} fill={item.fill} />
                ))}
                <LabelList
                  dataKey="qps"
                  position="top"
                  formatter={(v: number) => formatMetricValue(v)}
                  style={{ fill: '#e6eaf0', fontSize: 11.5, fontFamily: '"JetBrains Mono Variable", ui-monospace, monospace' }}
                />
              </Bar>
            </BarChart>
          </ResponsiveContainer>
        </div>

        <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] px-5 py-4">
          <div className="flex flex-wrap items-baseline justify-between gap-2 mb-2">
            <div className="text-[14px] font-medium text-[var(--dm-fg)]">延迟分位对比（Avg / P50 / P95 / P99）</div>
            <div className="flex items-center gap-3 text-[11.5px] text-[var(--dm-muted)]">
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#3f4552]" />
                直连 Mock LLM
              </span>
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#8e98ab]" />
                绕过缓存
              </span>
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#f8f9fc]" />
                命中缓存
              </span>
            </div>
          </div>
          <ResponsiveContainer width="100%" height={164}>
            <BarChart data={LATENCY_BENCHMARK} margin={{ top: 14, right: 12, left: -6, bottom: 0 }} barGap={4}>
              <CartesianGrid vertical={false} stroke="rgba(230,234,240,0.06)" />
              <XAxis dataKey="metric" axisLine={false} tickLine={false} tick={{ fill: '#b2bbc5', fontSize: 12 }} />
              <YAxis axisLine={false} tickLine={false} tick={{ fill: '#6e7681', fontSize: 11.5 }} unit="ms" width={54} />
              <Tooltip content={<BenchmarkTooltip unit="ms" />} cursor={{ fill: 'rgba(230,234,240,0.04)' }} />
              <Bar dataKey="baseline" name="直连 Mock LLM" fill="#3f4552" radius={[5, 5, 0, 0]} isAnimationActive={false} />
              <Bar dataKey="noCache" name="经网关，绕过语义缓存" fill="#8e98ab" radius={[5, 5, 0, 0]} isAnimationActive={false} />
              <Bar dataKey="cache" name="经网关，命中预热语义缓存" fill="#f8f9fc" radius={[5, 5, 0, 0]} isAnimationActive={false} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      {/* 语义缓存准确率、成本与反例边界实测表 */}
      <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] overflow-hidden">
        <div className="flex flex-wrap items-center justify-between gap-2 px-5 py-2.5 border-b border-[var(--dm-divider)]">
          <div className="text-[13.5px] font-medium text-[var(--dm-fg)]">
            真实上游语义缓存收益与误命中边界实测（6 题 / 组）
          </div>
          <div className="font-mono text-[11.5px] text-[var(--dm-subtle)]">
            命中收益 vs 反例绕过（X-Aegis-No-Cache）
          </div>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-[12.5px]">
            <thead>
              <tr className="text-left text-[11.5px] text-[var(--dm-subtle)] whitespace-nowrap">
                <th className="px-5 py-2 font-medium">场景</th>
                <th className="px-3 py-2 font-medium text-right">缓存命中</th>
                <th className="px-3 py-2 font-medium text-right">答对</th>
                <th className="px-3 py-2 font-medium text-right">首字 P50</th>
                <th className="px-3 py-2 font-medium text-right">总延迟 P50</th>
                <th className="px-3 py-2 font-medium text-right">上游 Token</th>
                <th className="px-5 py-2 font-medium text-right">该组估算费用</th>
              </tr>
            </thead>
            <tbody>
              {SEMANTIC_CACHE_EVAL.map((row) => {
                const rowClass =
                  row.tone === 'positive'
                    ? 'border-t border-[var(--dm-divider)] bg-[var(--dm-surface-high)]/55 text-[var(--dm-fg)]'
                    : row.tone === 'danger'
                      ? 'border-t border-[var(--dm-divider)] bg-[#e5484d]/[0.07] text-[var(--dm-muted)]'
                      : row.tone === 'recovery'
                        ? 'border-t border-[var(--dm-divider)] bg-[#3ecf8e]/[0.06] text-[var(--dm-muted)]'
                        : 'border-t border-[var(--dm-divider)] text-[var(--dm-muted)]'

                const correctClass =
                  row.tone === 'danger'
                    ? 'font-semibold text-[#f26d72]'
                    : row.tone === 'recovery'
                      ? 'font-semibold text-[#3ecf8e]'
                      : row.tone === 'positive'
                        ? 'font-medium text-[var(--dm-fg)]'
                        : ''

                return (
                  <tr key={row.scenario} className={rowClass}>
                    <td className="px-5 py-[7px] font-medium text-[var(--dm-fg)] whitespace-nowrap">{row.scenario}</td>
                    <td className="px-3 py-[7px] text-right font-mono tnum">{row.hit}</td>
                    <td className={`px-3 py-[7px] text-right font-mono tnum ${correctClass}`}>{row.correct}</td>
                    <td className="px-3 py-[7px] text-right font-mono tnum">{row.ttftP50}</td>
                    <td className="px-3 py-[7px] text-right font-mono tnum">{row.totalP50}</td>
                    <td className="px-3 py-[7px] text-right font-mono tnum">{row.tokens}</td>
                    <td className="px-5 py-[7px] text-right font-mono tnum font-medium text-[var(--dm-fg)]">
                      {row.cost}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
