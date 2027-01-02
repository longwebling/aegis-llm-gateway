import { ArrowUpRight } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { BlockedDonut, CHART_COLORS as colors, LatencyChart, ThroughputChart } from '@/components/charts'
import { ChannelTable } from '@/components/ChannelTable'
import { CallTable } from '@/components/EventBits'
import { PipelineFlow } from '@/components/PipelineFlow'
import { Empty, Segmented } from '@/components/ui/primitives'
import { outcome } from '@/lib/events'
import { fmtCompact, fmtInt, fmtMs, fmtPct, fmtUsd, shortId } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import { RANGES, useChannelStats, useOverview, useRange, useSummary, useTimeSeries } from '@/lib/queries'
import type { LlmCallEvent } from '@/lib/types'

function Legend({ items }: { items: Record<string, string> }) {
  return (
    <div className="legend">
      {Object.entries(items).map(([label, color]) => (
        <span key={label}>
          <i style={{ background: color }} />
          {label}
        </span>
      ))}
    </div>
  )
}

export default function Overview() {
  const summary = useSummary()
  const series = useTimeSeries()
  const config = useOverview()
  const stats = useChannelStats()
  const { events, generation } = useLiveEvents()
  const { range, setRange } = useRange()
  const [selected, setSelected] = useState<LlmCallEvent | null>(null)
  const last = events[0] && new Date(events[0].timestamp)
  const historical = last && last.toDateString() !== new Date().toDateString()
  const recentHint = historical ? '最近一条来自 ' + last.toLocaleDateString('zh-CN') : '实时事件，独立于统计窗口'
  const rangeInfo = RANGES[range]
  const pending = summary.isPlaceholderData || series.isPlaceholderData
  const s = pending ? undefined : summary.data
  const ts = pending ? undefined : series.data
  const empty = ts && !ts.requests.some(Boolean)
  const reads = !!s?.totalRequests
  const models = Object.entries(s?.requestsByModel ?? {}).sort((a, b) => b[1] - a[1])
  const paid = s ? s.totalRequests - s.cacheHitRequests : 0
  const values = [
    ['请求量', s ? fmtInt(s.totalRequests) : '—', s ? s.requestsPerSecond.toFixed(2) + ' 请求 / 秒' : ''],
    [
      '成功率',
      reads ? fmtPct(s.successRate, 2) : '—',
      s ? fmtInt(s.successRequests) + ' 成功 · ' + fmtInt(s.blockedRequests) + ' 拦截' : '',
    ],
    ['P95 延迟', s?.p95LatencyMs ? fmtMs(s.p95LatencyMs) : '—', s?.p50LatencyMs ? 'P50  ' + fmtMs(s.p50LatencyMs) : ''],
    [
      '平均首字延迟',
      s?.avgTtftMs ? fmtMs(s.avgTtftMs) : '—',
      s && reads ? '平均总耗时 ' + fmtMs(s.avgTotalLatencyMs) : '',
    ],
    ['缓存命中率', reads ? fmtPct(s.cacheHitRate) : '—', s ? fmtInt(s.cacheHitRequests) + ' 次回放' : ''],
    ['费用', s ? fmtUsd(s.totalCostAmount, 4) : '—', s ? fmtCompact(s.totalTokens) + ' tokens' : ''],
  ]
  return (
    <>
      <div className="page-title">
        <h1>网关总览</h1>
        <div className="flex gap-3 items-center">
          <span className="hidden sm:inline text-muted text-[13px]" role="status">
            {pending ? '正在切换统计窗口…' : '统计窗口'}
          </span>
          <Segmented
            value={range}
            onChange={setRange}
            options={[
              { value: '15m', label: '15 分钟' },
              { value: '1h', label: '1 小时' },
            ]}
          />
        </div>
      </div>
      {(summary.isError || series.isError) && (
        <p className="notice" role="alert">
          无法更新{summary.isError ? '窗口统计' : '趋势'}，请检查网关连接。
        </p>
      )}
      {pending && <p className="notice">正在加载最近 {rangeInfo.label} 的数据，请稍候。</p>}
      <dl className="metrics" aria-busy={pending || summary.isPending}>
        {values.map(([label, value, hint]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd className={value === '—' ? 'missing' : ''}>{value}</dd>
            <small>{hint}</small>
          </div>
        ))}
      </dl>

      {empty && !reads && !series.isError && !summary.isError ? (
        <div className="quiet">
          <div>
            <h2>请求与延迟趋势</h2>
            <p>最近 {rangeInfo.label} 没有请求。新请求到达后，趋势图会自动更新。</p>
          </div>
          <Link to="/playground" className="text-link">
            发送测试请求 <ArrowUpRight />
          </Link>
        </div>
      ) : (
        <section className="plots">
          <article>
            <div className="section-heading">
              <h2>
                请求吞吐 <small>次 / {ts?.stepSeconds ?? rangeInfo.step} 秒</small>
              </h2>
              <Legend items={{ 成功: colors.accent, 拦截: colors.warn, 失败: colors.bad }} />
            </div>
            <div className="chart">
              <ThroughputChart data={ts} height="100%" />
              {(!ts || empty) && (
                <span>{pending || series.isPending ? '正在读取…' : !ts ? '趋势不可用' : '当前窗口暂无请求'}</span>
              )}
            </div>
          </article>
          <article>
            <div className="section-heading">
              <h2>
                延迟趋势 <small>参考线 800 ms</small>
              </h2>
              <Legend items={{ P95: colors.warn, P50: colors.info, TTFT: colors.accent }} />
            </div>
            <div className="chart">
              <LatencyChart data={ts} height="100%" />
              {!ts?.p95LatencyMs.some(Boolean) && !ts?.avgTtftMs.some(Boolean) && (
                <span>{pending || series.isPending ? '正在读取…' : !ts ? '趋势不可用' : '暂无延迟样本'}</span>
              )}
            </div>
          </article>
        </section>
      )}

      <section className="pipeline">
        <div className="section-heading">
          <h2>实时请求链路</h2>
          {selected ? (
            <span className="text-[13px] text-muted">
              {shortId(selected.traceId)} {selected.httpStatus} · {outcome(selected).label}
            </span>
          ) : (
            <Legend
              items={{ 上游成功: colors.accent, 缓存命中: colors.info, 拦截或取消: colors.warn, 上游失败: colors.bad }}
            />
          )}
        </div>
        <PipelineFlow channels={config.data?.channels ?? []} selected={selected} blocked={s?.blockedByStage} />
        {config.isError && <p className="notice">网关配置加载失败，通道状态可能已过期。</p>}
      </section>

      <section className="block-section">
        <div className="section-heading">
          <h2 tabIndex={-1} data-focus-fallback>
            最近调用 <small className={!historical ? 'hidden sm:inline' : ''}>{recentHint}</small>
          </h2>
          <Link to="/audit" className="text-link">
            全部审计 <ArrowUpRight />
          </Link>
        </div>
        <CallTable key={generation} rows={events.slice(0, 7)} compact onSelect={setSelected} />
      </section>
      <section className="block-section">
        <div className="section-heading">
          <h2>
            上游通道 <small>自上次重置以来</small>
          </h2>
          <Link to="/channels" className="text-link">
            通道与路由 <ArrowUpRight />
          </Link>
        </div>
        {stats.isError && <p className="notice">累计统计更新失败。</p>}
        {config.data ? (
          <ChannelTable channels={config.data.channels} stats={stats.data} />
        ) : (
          <Empty title={config.isError ? '无法读取通道' : '正在加载通道…'} />
        )}
      </section>
      {reads && (
        <section className="plots distribution">
          <article>
            <h2>
              本地拦截分布 <small>{rangeInfo.label}</small>
            </h2>
            {s?.blockedRequests ? (
              <BlockedDonut data={s.blockedByStage} size={130} />
            ) : (
              <Empty title={s ? '当前窗口没有拦截' : '暂无统计'} />
            )}
          </article>
          <article>
            <h2>
              模型请求占比 <small>{rangeInfo.label}</small>
            </h2>
            {models.length ? (
              models.map(([name, n]) => {
                const pct = n / (s?.totalRequests || 1)
                return (
                  <div className="model-share" key={name}>
                    <span>{name}</span>
                    <meter min={0} max={1} value={pct} aria-label={name} />
                    <span>{fmtInt(n)}</span>
                    <span>{fmtPct(pct)}</span>
                  </div>
                )
              })
            ) : (
              <Empty title="暂无模型请求" hint="前往 Playground 发送测试请求" />
            )}
          </article>
        </section>
      )}
      {s && reads && (
        <div className="usage">
          <span>输入 {fmtInt(s.totalPromptTokens)} tokens</span>
          <span>输出 {fmtInt(s.totalCompletionTokens)} tokens</span>
          <span title="命中次数 × 未命中请求平均费用">
            缓存估算节省 {paid ? fmtUsd((s.totalCostAmount * s.cacheHitRequests) / paid, 4) : '—'}
          </span>
        </div>
      )}
    </>
  )
}
