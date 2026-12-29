import { ArrowRight, ShieldCheck, Timer } from 'lucide-react'
import { cbMeta } from '@/components/ChannelTable'
import { Badge, Card, CardHeader, StatusDot } from '@/components/ui/primitives'
import { fmtInt, fmtMs, fmtPct, fmtUsd } from '@/lib/format'
import { useChannelStats, useOverview } from '@/lib/queries'
import type { ChannelConfig, ChannelStat } from '@/lib/types'

export default function Channels() {
  const { data: ov } = useOverview()
  const { data: stats } = useChannelStats()
  const statMap = new Map((stats ?? []).map((s) => [s.channelName, s]))
  const stateOf = (name: string) => ov?.channels.find((c) => c.channelName === name)?.circuitBreakerState ?? 'DISABLED'

  return (
    <div className="space-y-4">
      <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-4 gap-4">
        {(ov?.channels ?? []).map((c) => (
          <ChannelCard key={c.channelName} c={c} s={statMap.get(c.channelName)} />
        ))}
      </div>

      <Card className="overflow-hidden">
        <CardHeader title="动态路由策略" hint="逻辑模型 → 主通道（按策略路由）→ 首字前故障自动 Failover 至备用通道" />
        <div className="divide-y divide-line">
          {(ov?.routes ?? []).map((r) => (
            <div key={r.logicalModel} className="flex flex-wrap items-center gap-x-4 gap-y-2.5 px-5 py-4 hover:bg-elevated/35 transition-colors">
              <div className="w-44 shrink-0">
                <div className="font-mono text-[13px] font-medium text-fg">{r.logicalModel}</div>
                <div className="mt-1.5 flex items-center gap-1.5">
                  <Badge tone="neutral" className="font-mono text-[11px]">
                    {r.strategy}
                  </Badge>
                  {r.enableCache && (
                    <Badge tone="ok" className="text-[11px]">
                      <ShieldCheck className="size-3" />
                      cache
                    </Badge>
                  )}
                </div>
              </div>

              <ArrowRight className="size-3.5 text-subtle shrink-0" />

              <div className="flex flex-wrap items-center gap-1.5">
                {r.primaryChannels.map((ch) => (
                  <ChannelChip key={ch} name={ch} state={stateOf(ch)} primary />
                ))}
              </div>

              {r.fallbackChannels.length > 0 && (
                <>
                  <span className="text-[11.5px] font-mono uppercase tracking-[0.06em] text-subtle">failover</span>
                  <div className="flex flex-wrap items-center gap-1.5">
                    {r.fallbackChannels.map((ch, i) => (
                      <span key={ch} className="inline-flex items-center gap-1.5">
                        {i > 0 && <ArrowRight className="size-3 text-subtle" />}
                        <ChannelChip name={ch} state={stateOf(ch)} />
                      </span>
                    ))}
                  </div>
                </>
              )}

              <span className="ml-auto inline-flex items-center gap-1.5 font-mono text-[12px] text-muted">
                <Timer className="size-3.5 text-subtle" />
                {fmtMs(r.timeoutMs)}
              </span>
            </div>
          ))}
        </div>
      </Card>
    </div>
  )
}

function ChannelChip({ name, state, primary }: { name: string; state: ChannelConfig['circuitBreakerState']; primary?: boolean }) {
  const m = cbMeta(state)
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 h-7 font-mono text-[12px] ${
        primary ? 'border-accent-soft/40 bg-accent/15 text-fg' : 'border-line bg-bg/60 text-muted'
      }`}
    >
      <StatusDot color={m.color} />
      {name}
    </span>
  )
}

/**
 * 消除「大圆角卡片内套 3 个小圆角盒子」的嵌套套娃：
 * 使用通栏贴边 divide-x 指标带 + 细分割线键值列表，对齐 Supabase Studio / Preline 精密面板。
 */
function ChannelCard({ c, s }: { c: ChannelConfig; s?: ChannelStat }) {
  const m = cbMeta(c.circuitBreakerState)
  const fr = c.failureRate < 0 ? null : c.failureRate
  return (
    <Card className="relative overflow-hidden flex flex-col">
      {c.circuitBreakerState !== 'CLOSED' && (
        <div className="absolute inset-x-0 top-0 h-[2px]" style={{ background: m.color }} />
      )}

      <div className="flex items-start justify-between gap-2 px-5 pt-4 pb-3.5">
        <div className="min-w-0">
          <div className="font-mono text-[13px] font-medium text-fg truncate">{c.channelName}</div>
          <div className="mt-0.5 text-[12px] text-muted truncate">
            {c.providerType} · <span className="font-mono text-[11.5px] text-subtle">{c.actualModel}</span>
          </div>
        </div>
        <Badge tone={m.tone} className="font-mono text-[11px] shrink-0">
          <StatusDot color={m.color} pulse={c.circuitBreakerState !== 'CLOSED'} />
          {m.label}
        </Badge>
      </div>

      {/* 通栏贴边三列指标带（无嵌套小盒子） */}
      <div className="grid grid-cols-3 divide-x divide-line border-y border-line bg-bg/45">
        <Metric label="失败率" value={fr == null ? '—' : `${fr.toFixed(1)}%`} warn={fr != null && fr >= 50} />
        <Metric label="慢调用" value={c.slowCallRate < 0 ? '—' : `${c.slowCallRate.toFixed(1)}%`} />
        <Metric label="窗口调用" value={`${c.failedCalls}/${c.bufferedCalls}`} />
      </div>

      {/* 极细失败率进度条 */}
      <div className="h-[2px] w-full bg-line overflow-hidden" title="滑动窗口失败率（阈值 50%）">
        <div className="h-full transition-all duration-500" style={{ width: `${Math.max(fr ?? 0, 1)}%`, background: m.color }} />
      </div>

      {/* 清晰键值行 */}
      <dl className="divide-y divide-line/60 px-5 py-2 text-[12px] flex-1">
        <Row label="累计调用" value={fmtInt(s?.requests)} mono />
        <Row label="错误率" value={s ? fmtPct(s.errorRate) : '—'} mono />
        <Row label="平均延迟" value={s ? fmtMs(s.avgLatencyMs) : '—'} mono />
        <Row label="累计费用" value={s ? fmtUsd(s.costAmount, 5) : '—'} mono />
        <Row label="单价 in / out (1k)" value={`$${c.inputPricePer1k} / $${c.outputPricePer1k}`} mono muted />
        <Row label="路由权重" value={String(c.weight)} mono />
      </dl>

      {c.notPermittedCalls > 0 && (
        <div className="border-t border-bad/25 bg-bad/10 px-5 py-2 text-[12px] font-medium text-bad">
          熔断已拒绝 {c.notPermittedCalls} 次
        </div>
      )}
    </Card>
  )
}

function Metric({ label, value, warn }: { label: string; value: string; warn?: boolean }) {
  return (
    <div className="px-3.5 py-2.5">
      <div className="text-[11px] text-subtle">{label}</div>
      <div className={`mt-1 font-display text-[16px] font-semibold leading-none tracking-[-0.02em] tnum ${warn ? 'text-bad' : 'text-fg'}`}>
        {value}
      </div>
    </div>
  )
}

function Row({ label, value, mono, muted }: { label: string; value: string; mono?: boolean; muted?: boolean }) {
  return (
    <div className="flex items-center justify-between py-2">
      <dt className="text-subtle">{label}</dt>
      <dd className={`tnum ${mono ? 'font-mono text-[12px]' : ''} ${muted ? 'text-muted' : 'text-fg'}`}>{value}</dd>
    </div>
  )
}
