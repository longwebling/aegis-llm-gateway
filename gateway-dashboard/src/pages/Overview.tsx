import { ArrowUpRight } from 'lucide-react'
import { Link } from 'react-router-dom'
import { BlockedDonut, CHART_COLORS, LatencyChart, ThroughputChart, Sparkline } from '@/components/charts'
import { ChannelTable } from '@/components/ChannelTable'
import { StageBadge, StatusBadge } from '@/components/EventBits'
import { KpiCard } from '@/components/KpiCard'
import { PipelineFlow, PipelineLegend } from '@/components/PipelineFlow'
import { Card, CardHeader, Empty } from '@/components/ui/primitives'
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

  const tail = (arr?: number[], n = 30) => (arr ?? []).slice(-n)
  const windowReq = (ts?.requests ?? []).reduce((a, b) => a + b, 0)
  const savedUsd = estimateSaved(s?.cacheHitRequests, s?.totalCostAmount, s?.totalRequests, s?.cacheHitRequests)

  return (
    <div className="grid grid-cols-2 xl:grid-cols-4 gap-3">
      {/* 吞吐大卡 */}
      <Card className="col-span-2 xl:row-span-2 flex flex-col">
        <CardHeader
          title="请求吞吐"
          hint={`最近 ${RANGES[range].label} · ${RANGES[range].step}s 粒度`}
          right={
            <div className="text-right">
              <div className="text-[12px] text-subtle">当前 RPS</div>
              <div className="text-[15px] font-semibold tnum">{(s?.requestsPerSecond ?? 0).toFixed(2)}</div>
            </div>
          }
        />
        <div className="px-4 flex items-baseline gap-2">
          <span className="text-[34px] font-semibold tracking-tight tnum leading-none">{fmtInt(s?.totalRequests)}</span>
          <span className="text-[12px] text-muted">累计请求 · 窗口内 {fmtInt(windowReq)}</span>
        </div>
        <div className="mt-auto px-2 pb-2 pt-3">
          <ThroughputChart data={ts} height={210} />
        </div>
      </Card>

      <KpiCard
        label="成功率"
        value={fmtPct(s?.successRate, 2)}
        sub={
          <>
            {fmtInt(s?.successRequests)} 成功 · <span className="text-warn">{fmtInt(s?.blockedRequests)}</span> 拦截
          </>
        }
      >
        <div className="mt-3 h-1 rounded-full bg-line overflow-hidden">
          <div className="h-full rounded-full bg-ok transition-all duration-700" style={{ width: `${(s?.successRate ?? 0) * 100}%` }} />
        </div>
      </KpiCard>

      <KpiCard
        label="TTFT 平均 / 延迟 P95"
        value={fmtMs(s?.avgTtftMs)}
        sub={`P50 ${fmtMs(s?.p50LatencyMs)} · P95 ${fmtMs(s?.p95LatencyMs)}`}
        spark={tail(ts?.avgTtftMs)}
        sparkColor={CHART_COLORS.ok}
      />

      <KpiCard
        label="语义缓存命中"
        value={fmtPct(s?.cacheHitRate)}
        sub={
          <>
            {fmtInt(s?.cacheHitRequests)} 次回放 · 估算节省 <span className="text-fg">{fmtUsd(savedUsd, 4)}</span>
          </>
        }
        spark={tail(ts?.cacheHits)}
        sparkColor={CHART_COLORS.ok}
      />

      <KpiCard
        label="估算费用"
        value={fmtUsd(s?.totalCostAmount, 4)}
        sub={`${fmtCompact(s?.totalTokens)} tokens · in ${fmtCompact(s?.totalPromptTokens)} / out ${fmtCompact(s?.totalCompletionTokens)}`}
        spark={tail(ts?.tokens)}
        sparkColor={CHART_COLORS.accent}
      />

      {/* 实时链路 */}
      <Card className="col-span-2 xl:col-span-4 overflow-hidden">
        <CardHeader title="实时请求链路" hint="每个光点是一条真实请求，止步于其被处理/拦截的治理层（SSE 推送）" right={<PipelineLegend />} />
        <div className="px-3 pb-2 grid-bg/0">
          <PipelineFlow channels={ov?.channels ?? []} blockedByStage={s?.blockedByStage} />
        </div>
      </Card>

      {/* 延迟 */}
      <Card className="col-span-2">
        <CardHeader title="延迟分位" hint="成功请求总耗时 P50 / P95，与首字延迟 TTFT" />
        <div className="px-2 pb-3">
          <LatencyChart data={ts} />
        </div>
      </Card>

      {/* 拦截分布 */}
      <Card className="col-span-2 xl:col-span-1">
        <CardHeader title="拦截分布" hint="按治理层统计的本地拦截" />
        <div className="px-4 pb-4 pt-1">
          <BlockedDonut data={s?.blockedByStage} size={128} />
        </div>
      </Card>

      {/* 模型分布 */}
      <Card className="col-span-2 xl:col-span-1">
        <CardHeader title="逻辑模型分布" hint="按请求数" />
        <div className="px-4 pb-4 space-y-2.5">
          {Object.entries(s?.requestsByModel ?? {}).length === 0 && <Empty title="暂无数据" />}
          {Object.entries(s?.requestsByModel ?? {})
            .sort((a, b) => b[1] - a[1])
            .map(([m, n]) => (
              <div key={m}>
                <div className="flex justify-between text-[12px]">
                  <span className="font-mono text-muted">{m}</span>
                  <span className="tnum">{fmtInt(n)}</span>
                </div>
                <div className="mt-1 h-1 rounded-full bg-line overflow-hidden">
                  <div className="h-full rounded-full bg-accent/80" style={{ width: `${(n / Math.max(1, s?.totalRequests ?? 1)) * 100}%` }} />
                </div>
              </div>
            ))}
        </div>
      </Card>

      {/* 通道 */}
      <Card className="col-span-2 xl:col-span-3">
        <CardHeader
          title="上游通道"
          hint="Resilience4j 熔断状态与调用统计"
          right={
            <Link to="/channels" className="text-[12px] text-muted hover:text-fg inline-flex items-center gap-1">
              详情 <ArrowUpRight className="size-3" />
            </Link>
          }
        />
        <ChannelTable channels={ov?.channels ?? []} stats={stats} />
      </Card>

      {/* 最新事件 */}
      <Card className="col-span-2 xl:col-span-1 flex flex-col">
        <CardHeader
          title="最新调用"
          right={
            <Link to="/audit" className="text-[12px] text-muted hover:text-fg inline-flex items-center gap-1">
              全部 <ArrowUpRight className="size-3" />
            </Link>
          }
        />
        <div className="px-2 pb-2 space-y-0.5">
          {events.length === 0 && <Empty title="暂无调用" hint="发送请求后实时出现" />}
          {events.slice(0, 7).map((e) => (
            <div key={`${e.traceId}-${e.timestamp}`} className="flex items-center gap-2 rounded-md px-2 py-1.5 hover:bg-elevated/60 animate-slide-in">
              <StatusBadge status={e.httpStatus} />
              <div className="min-w-0 flex-1">
                <div className="font-mono text-[12px] truncate">{shortId(e.traceId, 12)}</div>
                <StageBadge e={e} />
              </div>
              <div className="text-right">
                <div className="text-[12px] tnum">{fmtMs(e.totalLatencyMs)}</div>
                <div className="text-[11px] text-subtle tnum">{fmtTime(e.timestamp)}</div>
              </div>
            </div>
          ))}
        </div>
        {events.length > 0 && (
          <div className="mt-auto px-4 pb-3">
            <Sparkline values={events.slice(0, 40).reverse().map((e) => e.totalLatencyMs)} color={CHART_COLORS.muted} height={24} />
          </div>
        )}
      </Card>
    </div>
  )
}

/** 估算缓存节省：命中次数 × 未命中请求平均成本 */
function estimateSaved(hits?: number, cost?: number, total?: number, hitCount?: number) {
  const paid = Math.max(1, (total ?? 0) - (hitCount ?? 0))
  return ((cost ?? 0) / paid) * (hits ?? 0)
}
