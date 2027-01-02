import { ArrowRight } from 'lucide-react'
import { cbMeta, ChannelTable } from '@/components/ChannelTable'
import { Empty, StatusDot } from '@/components/ui/primitives'
import { fmtMs } from '@/lib/format'
import { useChannelStats, useOverview } from '@/lib/queries'

export default function Channels() {
  const { data, isError, isPending } = useOverview()
  const stats = useChannelStats()
  const states = new Map(data?.channels.map((c) => [c.channelName, c.circuitBreakerState]))
  function channel(name: string) {
    const state = states.get(name)
    return (
      <span className="route-name" title={state ?? '未知状态'}>
        {state && <StatusDot color={cbMeta(state).color} />}
        {name}
      </span>
    )
  }

  return (
    <>
      <div className="page-title">
        <h1>通道与路由</h1>
      </div>
      {isError && (
        <p className="notice" role="alert">
          无法更新通道配置，请检查网关连接。
        </p>
      )}
      {stats.isError && (
        <p className="notice" role="alert">
          累计统计更新失败。
        </p>
      )}
      {isPending && <Empty title="正在读取网关配置…" />}
      {data && (
        <>
          <section>
            <div className="section-heading">
              <h2>
                上游通道 <small>{data.channels.length} 条</small>
              </h2>
              <span className="note">失败率按熔断滑动窗口计算，累计值从上次重置开始。</span>
            </div>
            <ChannelTable channels={data.channels} stats={stats.data} />
          </section>
          <section className="block-section">
            <div className="section-heading">
              <h2>路由策略</h2>
              <span className="note">首字返回前发生故障，按顺序尝试备用通道。</span>
            </div>
            <div className="route-grid route-title">
              <span>逻辑模型</span>
              <span>策略</span>
              <span>主通道</span>
              <span>备用通道</span>
              <span>超时</span>
            </div>
            {data.routes.map((r) => (
              <div key={r.logicalModel} className="route-grid">
                <strong>{r.logicalModel}</strong>
                <div>
                  {r.strategy}
                  <small>{r.enableCache ? '缓存开启' : '缓存关闭'}</small>
                </div>
                <div>
                  <small className="mobile-only">主通道</small>
                  {r.primaryChannels.map((ch) => (
                    <div key={ch}>{channel(ch)}</div>
                  ))}
                </div>
                <div>
                  <small className="mobile-only">备用通道</small>
                  {r.fallbackChannels.length
                    ? r.fallbackChannels.map((ch, i) => (
                        <div className="flex items-center gap-2" key={ch}>
                          {i > 0 && <ArrowRight size={14} className="text-muted shrink-0" />}
                          {channel(ch)}
                        </div>
                      ))
                    : '—'}
                </div>
                <div>
                  <small className="mobile-only">超时</small>
                  {fmtMs(r.timeoutMs)}
                </div>
              </div>
            ))}
            {!data.routes.length && <Empty title="暂未配置模型路由" />}
          </section>
        </>
      )}
    </>
  )
}
