import { ArrowUpRight } from 'lucide-react'
import { Link } from 'react-router-dom'
import { BlockedDonut, CHART_COLORS, LatencyChart, Sparkline, ThroughputChart } from '@/components/charts'
import { ChannelTable } from '@/components/ChannelTable'
import { StageBadge, StatusBadge } from '@/components/EventBits'
import { PipelineFlow, PipelineLegend } from '@/components/PipelineFlow'
import { Badge, Card, CardHeader, Empty, StatCell, StatStrip } from '@/components/ui/primitives'
import { fmtCompact, fmtInt, fmtMs, fmtPct, fmtTime, fmtUsd, shortId } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import { RANGES, useChannelStats, useOverview, useRange, useSummary, useTimeSeries } from '@/lib/queries'

export default function Overview() {
  const { data: s } = useSummary()
  const { data: ts } = useTimeSeries()
  const { data: ov } = useOverview()
  const { data: stats } = useChannelStats()
  const { events } = useLiveEvents()
  const { range } = useRange()

  const savedUsd = estimateSaved(s?.cacheHitRequests, s?.totalCostAmount, s?.totalRequests, s?.cacheHitRequests)
  const modelEntries = Object.entries(s?.requestsByModel ?? {}).sort((a, b) => b[1] - a[1])

  return (
    <div className="space-y-4">
      {/* 1. Preline 横向联排 KPI 指标条（替代 4 个分散浮空大圆角卡片） */}
      <StatStrip>
        <StatCell
          label={`窗口请求 · ${RANGES[range].label}`}
          value={fmtInt(s?.totalRequests)}
          badge={
            <Badge tone="neutral" className="font-mono text-[11px]">
              {(s?.requestsPerSecond ?? 0).toFixed(2)} RPS
            </Badge>
          }
          sub={`${fmtCompact(s?.totalTokens)} tokens · in ${fmtCompact(s?.totalPromptTokens)} / out ${fmtCompact(s?.totalCompletionTokens)}`}
        />

        <StatCell
          label="请求成功率"
          value={fmtPct(s?.successRate, 2)}
          sub={
            <>
              <span className="text-fg">{fmtInt(s?.successRequests)}</span> 成功 ·{' '}
              <span className="text-warn">{fmtInt(s?.blockedRequests)}</span> 拦截
            </>
          }
        >
          <div className="mt-3 h-1 rounded-sm bg-line overflow-hidden">
            <div
              className="h-full rounded-sm bg-accent-soft transition-all duration-700"
              style={{ width: `${(s?.successRate ?? 0) * 100}%` }}
            />
          </div>
        </StatCell>

        <StatCell
          label="平均 TTFT / 延迟 P95"
          value={fmtMs(s?.avgTtftMs)}
          sub={
            <span className="font-mono text-[11.5px]">
              P50 {fmtMs(s?.p50LatencyMs)} · P95 {fmtMs(s?.p95LatencyMs)}
            </span>
          }
        >
          {(ts?.avgTtftMs?.length ?? 0) > 1 && (
            <div className="mt-2 -mx-1">
              <Sparkline values={ts?.avgTtftMs ?? []} color={CHART_COLORS.accent} height={22} />
            </div>
          )}
        </StatCell>

        <StatCell
          label="语义缓存命中 · 费用"
          value={fmtPct(s?.cacheHitRate)}
          badge={
            <span className="font-mono text-[12px] text-fg tnum">{fmtUsd(s?.totalCostAmount, 4)}</span>
          }
          sub={
            <>
              {fmtInt(s?.cacheHitRequests)} 次回放 · 估算节省 <span className="text-accent-soft font-mono">{fmtUsd(savedUsd, 4)}</span>
            </>
          }
        >
          {(ts?.cacheHits?.length ?? 0) > 1 && (
            <div className="mt-2 -mx-1">
              <Sparkline values={ts?.cacheHits ?? []} color={CHART_COLORS.ok} height={22} />
            </div>
          )}
        </StatCell>
      </StatStrip>

      {/* 2. 双列等宽核心时序图：吞吐与延迟分位 */}
      <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <Card>
          <CardHeader
            title="请求吞吐趋势"
            hint={`最近 ${RANGES[range].label} · ${RANGES[range].step}s 环形分桶`}
            right={
              <div className="flex items-center gap-3 text-[11.5px] text-muted">
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.accent }} />
                  成功
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.warn }} />
                  拦截
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.bad }} />
                  失败
                </span>
              </div>
            }
          />
          <div className="px-3 py-3">
            <ThroughputChart data={ts} height={220} />
          </div>
        </Card>

        <Card>
          <CardHeader
            title="延迟分位"
            hint="成功请求总耗时 P50 / P95，与首字延迟 TTFT"
            right={
              <div className="flex items-center gap-3 text-[11.5px] text-muted">
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.warn }} />
                  P95
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.info }} />
                  P50
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <span className="size-1.5 rounded-full" style={{ background: CHART_COLORS.accent }} />
                  TTFT
                </span>
              </div>
            }
          />
          <div className="px-3 py-3">
            <LatencyChart data={ts} height={220} />
          </div>
        </Card>
      </div>

      {/* 3. 通栏实时请求链路 */}
      <Card className="overflow-hidden">
        <CardHeader
          title="实时请求链路"
          hint="每个光点是一条真实请求，止步于其被处理或拦截的治理层（SSE 实时推送）"
          right={<PipelineLegend />}
        />
        <div className="px-4 py-3">
          <PipelineFlow channels={ov?.channels ?? []} blockedByStage={s?.blockedByStage} />
        </div>
      </Card>

      {/* 4. 宽敞双列分布诊断（彻底消除拦截分布图例截断） */}
      <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <Card>
          <CardHeader title="本地拦截分布" hint="按网关治理层统计（鉴权 / ACL / 安全护栏 / 限流 / 路由）" />
          <div className="px-5 py-4">
            <BlockedDonut data={s?.blockedByStage} size={148} />
          </div>
        </Card>

        <Card>
          <CardHeader title="逻辑模型分布" hint="当前窗口内各逻辑模型请求占比" />
          <div className="px-5 py-4">
            {modelEntries.length === 0 ? (
              <Empty title="暂无模型请求" hint="前往 Playground 发送测试请求后实时更新" />
            ) : (
              <div className="space-y-3.5">
                {modelEntries.map(([m, n]) => {
                  const pct = (n / Math.max(1, s?.totalRequests ?? 1)) * 100
                  return (
                    <div key={m}>
                      <div className="flex items-center justify-between text-[12.5px]">
                        <span className="font-mono text-fg">{m}</span>
                        <span className="font-mono tnum text-muted">
                          <span className="text-fg">{fmtInt(n)}</span>
                          <span className="ml-2 text-[11.5px] text-subtle">{pct.toFixed(1)}%</span>
                        </span>
                      </div>
                      <div className="mt-1.5 h-1.5 rounded-sm bg-line overflow-hidden">
                        <div className="h-full rounded-sm bg-accent-soft/85 transition-all duration-500" style={{ width: `${pct}%` }} />
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        </Card>
      </div>

      {/* 5. 上游通道 + 最新调用 */}
      <div className="grid grid-cols-1 xl:grid-cols-12 gap-4">
        <Card className="xl:col-span-8 overflow-hidden">
          <CardHeader
            title="上游通道"
            hint="Resilience4j 熔断状态与累计调用统计"
            right={
              <Link to="/channels" className="text-[12px] text-muted hover:text-fg inline-flex items-center gap-1 transition-colors">
                全部通道 <ArrowUpRight className="size-3.5" />
              </Link>
            }
          />
          <ChannelTable channels={ov?.channels ?? []} stats={stats} />
        </Card>

        <Card className="xl:col-span-4 flex flex-col overflow-hidden">
          <CardHeader
            title="最新调用"
            hint="实时审计事件流"
            right={
              <Link to="/audit" className="text-[12px] text-muted hover:text-fg inline-flex items-center gap-1 transition-colors">
                全部审计 <ArrowUpRight className="size-3.5" />
              </Link>
            }
          />
          <div className="divide-y divide-line/70">
            {events.length === 0 && <Empty title="暂无调用" hint="发送请求后实时出现" />}
            {events.slice(0, 7).map((e) => (
              <div key={`${e.traceId}-${e.timestamp}`} className="flex items-center gap-2.5 px-4 py-2.5 hover:bg-elevated/45 transition-colors animate-slide-in">
                <StatusBadge status={e.httpStatus} />
                <div className="min-w-0 flex-1">
                  <div className="font-mono text-[12px] text-fg truncate">{shortId(e.traceId, 12)}</div>
                  <StageBadge e={e} />
                </div>
                <div className="text-right shrink-0">
                  <div className="font-mono text-[12px] tnum text-fg">{fmtMs(e.totalLatencyMs)}</div>
                  <div className="font-mono text-[11px] text-subtle tnum">{fmtTime(e.timestamp)}</div>
                </div>
              </div>
            ))}
          </div>
          {events.length > 0 && (
            <div className="mt-auto border-t border-line px-4 py-2.5">
              <Sparkline values={events.slice(0, 40).reverse().map((e) => e.totalLatencyMs)} color={CHART_COLORS.muted} height={24} />
            </div>
          )}
        </Card>
      </div>
    </div>
  )
}

/** 估算缓存节省：命中次数 × 未命中请求平均成本 */
function estimateSaved(hits?: number, cost?: number, total?: number, hitCount?: number) {
  const paid = Math.max(1, (total ?? 0) - (hitCount ?? 0))
  return ((cost ?? 0) / paid) * (hits ?? 0)
}
