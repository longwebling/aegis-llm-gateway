import { StatusDot } from '@/components/ui/primitives'
import { fmtInt, fmtMs, fmtUsd } from '@/lib/format'
import type { ChannelConfig, ChannelStat, CircuitState } from '@/lib/types'

// eslint-disable-next-line react-refresh/only-export-components
export const CB_META: Record<string, { color: string; label: string; tone: 'ok' | 'warn' | 'bad' | 'neutral' }> = {
  CLOSED: { color: 'hsl(var(--ok))', label: 'CLOSED', tone: 'ok' },
  HALF_OPEN: { color: 'hsl(var(--warn))', label: 'HALF_OPEN', tone: 'warn' },
  OPEN: { color: 'hsl(var(--bad))', label: 'OPEN', tone: 'bad' },
  FORCED_OPEN: { color: 'hsl(var(--bad))', label: 'FORCED_OPEN', tone: 'bad' },
  DISABLED: { color: 'hsl(var(--subtle))', label: 'DISABLED', tone: 'neutral' },
  METRICS_ONLY: { color: 'hsl(var(--info))', label: 'METRICS_ONLY', tone: 'neutral' },
}

// eslint-disable-next-line react-refresh/only-export-components
export const cbMeta = (s: CircuitState) => CB_META[s] ?? CB_META.DISABLED

function FailureBar({ rate }: { rate: number }) {
  const r = rate < 0 ? 0 : rate
  const color = r >= 50 ? 'hsl(var(--bad))' : r >= 10 ? 'hsl(var(--warn))' : 'hsl(var(--ok))'
  return (
    <div className="flex items-center gap-2">
      <div className="h-1.5 w-full rounded-full bg-line overflow-hidden">
        <div className="h-full rounded-full transition-all duration-500" style={{ width: `${Math.max(r, rate < 0 ? 0 : 2)}%`, background: color }} />
      </div>
      <span className="w-12 text-right tnum text-[12px] text-muted">{rate < 0 ? '—' : `${r.toFixed(1)}%`}</span>
    </div>
  )
}

export function ChannelTable({ channels, stats }: { channels: ChannelConfig[]; stats?: ChannelStat[] }) {
  const statMap = new Map((stats ?? []).map((s) => [s.channelName, s]))
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-[13px]">
        <thead>
          <tr className="text-left text-[12px] text-subtle whitespace-nowrap">
            <th className="px-4 py-2 font-medium">通道</th>
            <th className="px-2 py-2 font-medium">厂商 / 模型</th>
            <th className="px-2 py-2 font-medium">权重</th>
            <th className="px-2 py-2 font-medium">熔断</th>
            <th className="px-2 py-2 font-medium w-[180px]">失败率 (滑动窗口)</th>
            <th className="px-2 py-2 font-medium text-right">调用</th>
            <th className="px-2 py-2 font-medium text-right">平均延迟</th>
            <th className="px-4 py-2 font-medium text-right">费用</th>
          </tr>
        </thead>
        <tbody>
          {channels.map((c) => {
            const m = cbMeta(c.circuitBreakerState)
            const s = statMap.get(c.channelName)
            return (
              <tr key={c.channelName} className="border-t border-line hover:bg-elevated/50 transition-colors">
                <td className="px-4 py-2.5">
                  <div className="flex items-center gap-2.5">
                    <StatusDot color={m.color} pulse={c.circuitBreakerState !== 'CLOSED'} />
                    <span className="font-mono text-[12.5px]">{c.channelName}</span>
                  </div>
                </td>
                <td className="px-2 py-2.5">
                  <div className="text-fg">{c.providerType}</div>
                  <div className="text-[12px] text-subtle font-mono">{c.actualModel}</div>
                </td>
                <td className="px-2 py-2.5 tnum text-muted">{c.weight}</td>
                <td className="px-2 py-2.5">
                  <span className="font-mono text-[12px]" style={{ color: m.color }}>
                    {m.label}
                  </span>
                </td>
                <td className="px-2 py-2.5">
                  <FailureBar rate={c.failureRate} />
                </td>
                <td className="px-2 py-2.5 text-right tnum">{fmtInt(s?.requests)}</td>
                <td className="px-2 py-2.5 text-right tnum text-muted">{s ? fmtMs(s.avgLatencyMs) : '—'}</td>
                <td className="px-4 py-2.5 text-right tnum font-mono text-[12px] text-muted">{s ? fmtUsd(s.costAmount, 5) : '—'}</td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}
