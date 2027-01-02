import { ChevronDown } from 'lucide-react'
import { Fragment, useState } from 'react'
import { Empty, StatusDot } from '@/components/ui/primitives'
import { fmtInt, fmtMs, fmtPct, fmtUsd } from '@/lib/format'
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

export function ChannelTable({ channels, stats }: { channels: ChannelConfig[]; stats?: ChannelStat[] }) {
  const statMap = new Map((stats ?? []).map((s) => [s.channelName, s]))
  const [expanded, setExpanded] = useState<string>()
  if (!channels.length) return <Empty title="尚未配置上游通道" />
  return (
    <table className="data-table channels">
      <thead>
        <tr>
          <th>通道</th>
          <th className="provider">厂商 / 模型</th>
          <th>熔断状态</th>
          <th className="num rate">窗口失败率</th>
          <th className="num total">累计调用</th>
          <th className="num">平均延迟</th>
          <th className="num price">累计费用</th>
        </tr>
      </thead>
      <tbody>
        {channels.map((c) => {
          const name = c.channelName
          const open = expanded === name
          const m = cbMeta(c.circuitBreakerState)
          const s = statMap.get(name)
          const rate = c.failureRate < 0 ? '—' : c.failureRate.toFixed(1) + '%'
          const detail = [
            ['厂商 / 模型', c.providerType + ' / ' + c.actualModel],
            ['路由权重', c.weight],
            ['输入 / 输出单价（千 Token）', '$' + c.inputPricePer1k + ' / $' + c.outputPricePer1k],
            ['窗口失败率', rate],
            ['窗口失败 / 调用', c.failedCalls + ' / ' + c.bufferedCalls],
            ['窗口慢调用率', c.slowCallRate < 0 ? '—' : c.slowCallRate.toFixed(1) + '%'],
            ['熔断拒绝', c.notPermittedCalls],
            ['累计调用', s ? fmtInt(s.requests) : '—'],
            ['累计错误率', s ? fmtPct(s.errorRate) : '—'],
            ['累计费用', s ? fmtUsd(s.costAmount, 5) : '—'],
          ]
          return (
            <Fragment key={name}>
              <tr className={open ? 'selected' : ''}>
                <td>
                  <button aria-expanded={open} onClick={() => setExpanded(open ? undefined : name)}>
                    <ChevronDown size={15} className={open ? '' : '-rotate-90'} />
                    <span>{name}</span>
                  </button>
                </td>
                <td className="provider" title={c.providerType + ' / ' + c.actualModel}>
                  {c.providerType} / {c.actualModel}
                </td>
                <td>
                  <span className="breaker">
                    <StatusDot color={m.color} />
                    {m.label}
                  </span>
                </td>
                <td className="num rate">{rate}</td>
                <td className="num total">{s ? fmtInt(s.requests) : '—'}</td>
                <td className="num">{s ? fmtMs(s.avgLatencyMs) : '—'}</td>
                <td className="num price">{s ? fmtUsd(s.costAmount, 5) : '—'}</td>
              </tr>
              {open && (
                <tr>
                  <td colSpan={7} className="channel-detail">
                    <strong>{name}</strong>
                    <dl>
                      {detail.map(([key, value]) => (
                        <div key={key}>
                          <dt>{key}</dt>
                          <dd>{value}</dd>
                        </div>
                      ))}
                    </dl>
                  </td>
                </tr>
              )}
            </Fragment>
          )
        })}
      </tbody>
    </table>
  )
}
