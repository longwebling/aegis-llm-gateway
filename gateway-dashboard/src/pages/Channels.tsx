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
    <div className="space-y-3">
      <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-4 gap-3">
        {(ov?.channels ?? []).map((c) => (
          <ChannelCard key={c.channelName} c={c} s={statMap.get(c.channelName)} />
        ))}
      </div>

      <Card>
        <CardHeader title="动态路由策略" hint="逻辑模型 → 主通道（按策略选择）→ 首字前失败自动 Failover 至备用通道" />
        <div className="divide-y divide-line">
          {(ov?.routes ?? []).map((r) => (
            <div key={r.logicalModel} className="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3.5">
              <div className="w-40 shrink-0">
                <div className="font-mono text-[13px] text-fg">{r.logicalModel}</div>
                <div className="mt-1 flex items-center gap-1.5">
                  <Badge tone="accent">{r.strategy}</Badge>
                  {r.enableCache && (
                    <Badge tone="ok">
                      <ShieldCheck className="size-3" />
                      cache
                    </Badge>
                  )}
                </div>
              </div>
              <ArrowRight className="size-4 text-subtle" />
              <div className="flex flex-wrap items-center gap-1.5">
                {r.primaryChannels.map((ch) => (
                  <ChannelChip key={ch} name={ch} state={stateOf(ch)} primary />
                ))}
              </div>
              {r.fallbackChannels.length > 0 && (
                <>
                  <span className="text-[12px] text-subtle">failover</span>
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
              <span className="ml-auto inline-flex items-center gap-1 text-[12px] text-subtle">
                <Timer className="size-3.5" />
                timeout {fmtMs(r.timeoutMs)}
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
      className={`inline-flex items-center gap-1.5 rounded-md border px-2 h-7 font-mono text-[12px] ${primary ? 'border-accent/40 bg-accent/5 text-fg' : 'border-line text-muted'}`}
    >
      <StatusDot color={m.color} />
      {name}
    </span>
  )
}

function ChannelCard({ c, s }: { c: ChannelConfig; s?: ChannelStat }) {
  const m = cbMeta(c.circuitBreakerState)
  const fr = c.failureRate < 0 ? null : c.failureRate
  return (
    <Card className="p-4 relative overflow-hidden">
      {c.circuitBreakerState !== 'CLOSED' && (
        <div className="absolute inset-x-0 top-0 h-0.5" style={{ background: m.color }} />
      )}
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <div className="font-mono text-[13px] truncate">{c.channelName}</div>
          <div className="text-[12px] text-subtle truncate">
            {c.providerType} · {c.actualModel}
          </div>
        </div>
        <Badge tone={m.tone} className="font-mono">
          <StatusDot color={m.color} pulse={c.circuitBreakerState !== 'CLOSED'} />
          {m.label}
        </Badge>
      </div>

      <div className="mt-4 grid grid-cols-3 gap-2">
        <Metric label="失败率" value={fr == null ? '—' : `${fr.toFixed(1)}%`} warn={fr != null && fr >= 50} />
        <Metric label="慢调用" value={c.slowCallRate < 0 ? '—' : `${c.slowCallRate.toFixed(1)}%`} />
        <Metric label="窗口调用" value={`${c.failedCalls}/${c.bufferedCalls}`} />
      </div>

      <div className="mt-3 h-1 rounded-full bg-line overflow-hidden" title="滑动窗口失败率（阈值 50%）">
        <div className="relative h-full rounded-full transition-all" style={{ width: `${Math.max(fr ?? 0, 1)}%`, background: m.color }} />
      </div>

      <div className="mt-4 grid grid-cols-2 gap-y-1.5 text-[12px]">
        <span className="text-subtle">累计调用</span>
        <span className="text-right tnum">{fmtInt(s?.requests)}</span>
        <span className="text-subtle">错误率</span>
        <span className="text-right tnum">{s ? fmtPct(s.errorRate) : '—'}</span>
        <span className="text-subtle">平均延迟</span>
        <span className="text-right tnum">{s ? fmtMs(s.avgLatencyMs) : '—'}</span>
        <span className="text-subtle">费用</span>
        <span className="text-right tnum font-mono">{s ? fmtUsd(s.costAmount, 5) : '—'}</span>
        <span className="text-subtle">单价 in/out (1k)</span>
        <span className="text-right tnum font-mono text-muted">
          ${c.inputPricePer1k} / ${c.outputPricePer1k}
        </span>
        <span className="text-subtle">权重</span>
        <span className="text-right tnum">{c.weight}</span>
      </div>
      {c.notPermittedCalls > 0 && <div className="mt-3 text-[12px] text-bad">熔断拒绝 {c.notPermittedCalls} 次</div>}
    </Card>
  )
}

function Metric({ label, value, warn }: { label: string; value: string; warn?: boolean }) {
  return (
    <div className="rounded-lg border border-line bg-bg px-2.5 py-2">
      <div className="text-[11px] text-subtle">{label}</div>
      <div className={`text-[15px] font-semibold tnum ${warn ? 'text-bad' : ''}`}>{value}</div>
    </div>
  )
}
