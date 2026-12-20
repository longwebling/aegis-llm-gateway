import { Bar, BarChart, CartesianGrid, Cell, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { DEEPSEEK_COMPARISON, LATENCY_BENCHMARK, THROUGHPUT_BENCHMARK } from '@/data/showcase-slides'

const KPI_HIGHLIGHTS = [
  {
    value: '6.4×',
    label: '语义缓存吞吐跃升',
    detail: '239.7 → 1,532.9 QPS · 命中率 100%',
  },
  {
    value: '-60.3%',
    label: '高并发长尾延迟降幅',
    detail: '全治理无缓存 P95 204ms vs 直连基线 514ms',
  },
  {
    value: '100%',
    label: '相似长问答成本节省',
    detail: 'DeepSeek 流式实测 TTFT 294ms → < 10ms',
  },
]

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
              {entry.value} {unit}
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
    <div className="w-full max-w-[1260px] max-h-[calc(100vh-140px)] overflow-y-auto px-1 py-2 space-y-6">
      {/* 顶部标题 */}
      <div className="flex flex-col lg:flex-row lg:items-end justify-between gap-3">
        <div>
          <div className="text-[12px] font-medium uppercase tracking-[0.14em] text-[var(--dm-muted)]">{eyebrow}</div>
          <h1 className="mt-2 text-[clamp(1.75rem,2.8vw,2.5rem)] font-medium leading-[1.12] tracking-[-0.02em] text-[var(--dm-fg)]">
            {title}
          </h1>
        </div>
        <p className="max-w-[540px] text-[14px] leading-[1.6] text-[var(--dm-muted)] lg:text-right">{summary}</p>
      </div>

      {/* 三大核心收益指标 */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
        {KPI_HIGHLIGHTS.map((k) => (
          <div
            key={k.label}
            className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] px-6 py-5"
          >
            <div className="text-[clamp(2rem,3vw,2.75rem)] font-medium leading-none tracking-[-0.03em] text-[var(--dm-fg)] tnum">
              {k.value}
            </div>
            <div className="mt-2.5 text-[15px] font-medium text-[var(--dm-fg)]">{k.label}</div>
            <div className="mt-1 text-[13px] text-[var(--dm-muted)] tnum">{k.detail}</div>
          </div>
        ))}
      </div>

      {/* 双列对比图表 */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] p-5">
          <div className="flex items-baseline justify-between gap-2 mb-3">
            <div className="text-[15px] font-medium text-[var(--dm-fg)]">三组压测场景吞吐量对比</div>
            <div className="text-[12px] text-[var(--dm-muted)] font-mono">QPS · 越高越好</div>
          </div>
          <ResponsiveContainer width="100%" height={200}>
            <BarChart data={THROUGHPUT_BENCHMARK} margin={{ top: 8, right: 12, left: -8, bottom: 0 }} barSize={44}>
              <CartesianGrid vertical={false} stroke="rgba(230,234,240,0.06)" />
              <XAxis dataKey="short" axisLine={false} tickLine={false} tick={{ fill: '#b2bbc5', fontSize: 12 }} />
              <YAxis axisLine={false} tickLine={false} tick={{ fill: '#6e7681', fontSize: 12 }} />
              <Tooltip content={<BenchmarkTooltip unit="QPS" />} cursor={{ fill: 'rgba(230,234,240,0.04)' }} />
              <Bar dataKey="qps" name="吞吐量" radius={[8, 8, 0, 0]} isAnimationActive={false}>
                {THROUGHPUT_BENCHMARK.map((item) => (
                  <Cell key={item.short} fill={item.fill} />
                ))}
              </Bar>
            </BarChart>
          </ResponsiveContainer>
        </div>

        <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] p-5">
          <div className="flex flex-wrap items-baseline justify-between gap-2 mb-3">
            <div className="text-[15px] font-medium text-[var(--dm-fg)]">延迟分位对比（Avg / P50 / P95 / P99）</div>
            <div className="flex items-center gap-3 text-[12px] text-[var(--dm-muted)]">
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#3f4552]" />
                直连基线
              </span>
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#8e98ab]" />
                网关无缓存
              </span>
              <span className="inline-flex items-center gap-1.5">
                <span className="size-2 rounded-full bg-[#f8f9fc]" />
                开启缓存
              </span>
            </div>
          </div>
          <ResponsiveContainer width="100%" height={200}>
            <BarChart data={LATENCY_BENCHMARK} margin={{ top: 8, right: 12, left: -8, bottom: 0 }} barGap={4}>
              <CartesianGrid vertical={false} stroke="rgba(230,234,240,0.06)" />
              <XAxis dataKey="metric" axisLine={false} tickLine={false} tick={{ fill: '#b2bbc5', fontSize: 12 }} />
              <YAxis axisLine={false} tickLine={false} tick={{ fill: '#6e7681', fontSize: 12 }} unit="ms" width={54} />
              <Tooltip content={<BenchmarkTooltip unit="ms" />} cursor={{ fill: 'rgba(230,234,240,0.04)' }} />
              <Bar dataKey="baseline" name="直连基线" fill="#3f4552" radius={[5, 5, 0, 0]} isAnimationActive={false} />
              <Bar dataKey="noCache" name="Aegis 无缓存" fill="#8e98ab" radius={[5, 5, 0, 0]} isAnimationActive={false} />
              <Bar dataKey="cache" name="Aegis 语义缓存" fill="#f8f9fc" radius={[5, 5, 0, 0]} isAnimationActive={false} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      {/* 真实 DeepSeek 长文本流式对比表 */}
      <div className="rounded-2xl bg-[var(--dm-surface)] border border-[var(--dm-divider)] overflow-hidden">
        <div className="flex flex-wrap items-center justify-between gap-2 px-5 py-3.5 border-b border-[var(--dm-divider)]">
          <div className="text-[14px] font-medium text-[var(--dm-fg)]">
            真实上游 DeepSeek（<span className="font-mono">deepseek-v4-pro</span>）长文本 SSE 流式实测
          </div>
          <div className="font-mono text-[12px] text-[var(--dm-subtle)]">java benchmark/AegisLoadTest.java</div>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-[13px]">
            <thead>
              <tr className="text-left text-[12px] text-[var(--dm-subtle)] whitespace-nowrap">
                <th className="px-5 py-2.5 font-medium">调用轮次</th>
                <th className="px-3 py-2.5 font-medium">路由模型 → 实际通道</th>
                <th className="px-3 py-2.5 font-medium text-right">首字延迟 (TTFT)</th>
                <th className="px-3 py-2.5 font-medium text-right">总耗时</th>
                <th className="px-3 py-2.5 font-medium text-right">消耗 Tokens</th>
                <th className="px-5 py-2.5 font-medium text-right">上游 Token 成本</th>
              </tr>
            </thead>
            <tbody>
              {DEEPSEEK_COMPARISON.map((row) => (
                <tr
                  key={row.round}
                  className={
                    row.highlight
                      ? 'border-t border-[var(--dm-divider)] bg-[var(--dm-surface-high)]/60 text-[var(--dm-fg)]'
                      : 'border-t border-[var(--dm-divider)] text-[var(--dm-muted)]'
                  }
                >
                  <td className="px-5 py-3 font-medium text-[var(--dm-fg)]">{row.round}</td>
                  <td className="px-3 py-3 font-mono text-[12px]">{row.route}</td>
                  <td className="px-3 py-3 text-right font-mono tnum font-medium">{row.ttft}</td>
                  <td className="px-3 py-3 text-right font-mono tnum">{row.total}</td>
                  <td className="px-3 py-3 text-right font-mono tnum">{row.tokens}</td>
                  <td className="px-5 py-3 text-right font-medium">{row.cost}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
