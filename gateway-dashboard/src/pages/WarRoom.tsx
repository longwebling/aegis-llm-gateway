import { Minimize2, Play, Square, Zap } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { CYBER_THEME, PipelineFlow, PipelineLegend } from '@/components/PipelineFlow'
import { burstScript, demoScript, runDemo } from '@/lib/demo-traffic'
import { fmtCompact, fmtInt, fmtMs, fmtPct, fmtTime, fmtUsd, shortId, STAGE_META } from '@/lib/format'
import { useLiveEvents } from '@/lib/live-events'
import { useChannelStats, useOverview, useSummary, useTimeSeries } from '@/lib/queries'

const STATE_VIEW: Record<string, { color: string; text: string }> = {
  CLOSED: { color: '#39ff14', text: 'ONLINE' },
  HALF_OPEN: { color: '#ffd400', text: 'PROBE' },
  OPEN: { color: '#ff2b5e', text: 'TRIPPED' },
  FORCED_OPEN: { color: '#ff2b5e', text: 'FORCED' },
  DISABLED: { color: '#5b7a99', text: 'OFFLINE' },
}

export default function WarRoom() {
  const navigate = useNavigate()
  const { data: s } = useSummary()
  const { data: ov } = useOverview()
  const { data: stats } = useChannelStats()
  const { data: ts } = useTimeSeries()
  const { events, status } = useLiveEvents()
  const [clock, setClock] = useState(() => new Date().toLocaleTimeString('zh-CN', { hour12: false }))
  const [running, setRunning] = useState<null | 'mixed' | 'burst'>(null)
  const ctrl = useRef<AbortController | null>(null)

  useEffect(() => {
    const id = setInterval(() => setClock(new Date().toLocaleTimeString('zh-CN', { hour12: false })), 1000)
    return () => clearInterval(id)
  }, [])

  useEffect(() => () => ctrl.current?.abort(), [])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') navigate('/')
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [navigate])

  const triggerDemo = async (kind: 'mixed' | 'burst') => {
    if (running) {
      ctrl.current?.abort()
      setRunning(null)
      return
    }
    ctrl.current = new AbortController()
    setRunning(kind)
    const steps = kind === 'mixed' ? demoScript() : burstScript(70)
    await runDemo(steps, {
      intervalMs: kind === 'mixed' ? 380 : 0,
      concurrency: kind === 'mixed' ? 1 : 8,
      signal: ctrl.current.signal,
      onProgress: () => undefined,
    })
    setRunning(null)
  }

  const statMap = new Map((stats ?? []).map((c) => [c.channelName, c]))
  const rpsSeries = (ts?.rps ?? []).slice(-36)
  const maxRps = Math.max(1, ...rpsSeries)

  return (
    <div className="min-h-screen bg-[#05070d] text-[#cfe8ff] font-mono relative overflow-hidden cyber-grid flex flex-col">
      {/* 扫描线光效 */}
      <div
        className="pointer-events-none fixed inset-0 z-10 opacity-60 animate-scan"
        style={{
          background: 'linear-gradient(180deg, transparent 0%, rgba(0,240,255,0.05) 50%, transparent 100%)',
        }}
      />

      {/* 顶栏 */}
      <header className="relative z-20 flex flex-wrap items-center justify-between gap-3 border-b border-cyber-c/20 bg-[#05070d]/85 px-6 py-3.5 backdrop-blur">
        <div className="flex items-center gap-3">
          <img src="/aegis.svg" alt="" className="size-6" />
          <div className="text-[14px] tracking-[0.22em]">
            <span className="text-cyber-c glow-c font-bold">AEGIS</span>
            <span className="text-[#5b7a99] mx-2">//</span>
            <span className="text-cyber-m glow-m font-semibold">COMMAND CENTER</span>
          </div>
          <span className="hidden md:inline-flex items-center gap-1.5 border border-cyber-c/25 bg-cyber-c/5 px-2 py-0.5 text-[11px] text-cyber-c">
            <span
              className="size-2 rounded-full"
              style={{
                background: status === 'live' ? '#39ff14' : '#ffd400',
                boxShadow: status === 'live' ? '0 0 8px #39ff14' : undefined,
              }}
            />
            SSE::{status.toUpperCase()}
          </span>
        </div>

        <div className="flex items-center gap-2.5 text-[12px]">
          <button
            onClick={() => triggerDemo('mixed')}
            className="inline-flex items-center gap-1.5 border border-cyber-c/40 bg-cyber-c/10 px-3 py-1 text-cyber-c hover:bg-cyber-c/20 transition-colors"
          >
            {running === 'mixed' ? <Square className="size-3.5" /> : <Play className="size-3.5" />}
            {running === 'mixed' ? 'STOP' : 'DEMO TRAFFIC'}
          </button>
          <button
            onClick={() => triggerDemo('burst')}
            className="inline-flex items-center gap-1.5 border border-cyber-m/40 bg-cyber-m/10 px-3 py-1 text-cyber-m hover:bg-cyber-m/20 transition-colors"
          >
            {running === 'burst' ? <Square className="size-3.5" /> : <Zap className="size-3.5" />}
            {running === 'burst' ? 'STOP' : 'BURST 429'}
          </button>
          <span className="hidden sm:inline text-[#6f93b8] tnum px-2">UTC+8 {clock}</span>
          <button
            onClick={() => navigate('/')}
            className="inline-flex items-center gap-1.5 border border-[#29435c] px-2.5 py-1 text-[#8fb8dc] hover:border-cyber-c hover:text-cyber-c transition-colors"
            title="退出大屏 (Esc)"
          >
            <Minimize2 className="size-3.5" /> EXIT [ESC]
          </button>
        </div>
      </header>

      {/* 主体 */}
      <main className="relative z-20 flex-1 p-5 space-y-4 max-w-[1680px] w-full mx-auto flex flex-col">
        {/* 6 个核心指标 */}
        <section className="grid grid-cols-2 sm:grid-cols-3 xl:grid-cols-6 gap-3">
          <CyberKpi label="TOTAL REQUESTS" value={fmtInt(s?.totalRequests)} sub={`RPS ${(s?.requestsPerSecond ?? 0).toFixed(2)}`} cls="text-cyber-c glow-c" />
          <CyberKpi label="SUCCESS RATE" value={fmtPct(s?.successRate, 2)} sub={`BLOCKED ${fmtInt(s?.blockedRequests)}`} cls="text-cyber-g glow-g" />
          <CyberKpi label="SEMANTIC CACHE" value={fmtPct(s?.cacheHitRate, 1)} sub={`HITS ${fmtInt(s?.cacheHitRequests)}`} cls="text-cyber-m glow-m" />
          <CyberKpi label="AVG TTFT / P95" value={fmtMs(s?.avgTtftMs)} sub={`P95 ${fmtMs(s?.p95LatencyMs)}`} cls="text-cyber-c glow-c" />
          <CyberKpi label="TOKEN VOLUME" value={fmtCompact(s?.totalTokens)} sub={`IN ${fmtCompact(s?.totalPromptTokens)} / OUT ${fmtCompact(s?.totalCompletionTokens)}`} cls="text-[#cfe8ff]" />
          <CyberKpi label="ESTIMATED COST" value={fmtUsd(s?.totalCostAmount, 4)} sub="BILLING LIVE" cls="text-cyber-y glow-y" />
        </section>

        {/* 实时请求链路拓扑 */}
        <section className="cyber-bracket border border-cyber-c/25 bg-[#06101c]/80 p-4">
          <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
            <div className="text-[12px] tracking-[0.18em] text-[#6f93b8]">
              &gt; LIVE_REQUEST_PIPELINE.trace // AUTH → ACL → GUARDRAIL → CACHE → RATE_LIMIT → ROUTER → UPSTREAM
            </div>
            <PipelineLegend theme={CYBER_THEME} />
          </div>
          <PipelineFlow channels={ov?.channels ?? []} blockedByStage={s?.blockedByStage} theme={CYBER_THEME} />
        </section>

        {/* 底部三栏：实时审计流 + 上游熔断矩阵 + 吞吐脉冲与拦截统计 */}
        <section className="grid grid-cols-1 lg:grid-cols-12 gap-4 flex-1 min-h-0">
          {/* 实时审计流 */}
          <div className="lg:col-span-6 cyber-bracket border border-cyber-c/25 bg-[#06101c]/80 p-4 flex flex-col min-h-[260px]">
            <div className="flex items-center justify-between text-[12px] tracking-[0.18em] text-[#6f93b8] mb-2.5">
              <span>&gt; tail -f /var/log/aegis/audit.stream</span>
              <span className="text-cyber-c tnum">{events.length} EVENTS</span>
            </div>
            <div className="flex-1 overflow-y-auto space-y-1.5 text-[12px]">
              {events.length === 0 && (
                <div className="text-[#5b7a99] py-10 text-center">WAITING FOR INCOMING TRAFFIC... CLICK [DEMO TRAFFIC] ABOVE</div>
              )}
              {events.slice(0, 14).map((e) => {
                const ok = e.httpStatus >= 200 && e.httpStatus < 300
                const statusColor = ok ? '#39ff14' : e.httpStatus === 429 ? '#ffd400' : '#ff2b5e'
                return (
                  <div
                    key={`${e.traceId}-${e.timestamp}`}
                    className="flex items-center gap-2.5 border-b border-cyber-c/10 pb-1 animate-slide-in whitespace-nowrap overflow-hidden"
                  >
                    <span className="text-[#5b7a99] tnum">[{fmtTime(e.timestamp)}]</span>
                    <span className="text-cyber-c">{shortId(e.traceId, 10)}</span>
                    <span className="text-[#9ec3e6] truncate max-w-[120px]">{e.logicalModel}</span>
                    <span className="text-[#5b7a99]">→</span>
                    <span className="text-[#cfe8ff] truncate max-w-[150px]">{e.actualChannel}</span>
                    <span className="font-bold tnum" style={{ color: statusColor }}>
                      {e.httpStatus}
                    </span>
                    <span
                      className="px-1.5 py-0.2 text-[11px]"
                      style={{
                        color: e.cacheHit ? '#ff2bd6' : STAGE_META[e.stage].color,
                        border: `1px solid ${e.cacheHit ? 'rgba(255,43,214,.4)' : 'rgba(0,240,255,.2)'}`,
                      }}
                    >
                      {e.cacheHit ? 'CACHE_HIT' : (e.errorCode ?? e.stage)}
                    </span>
                    <span className="ml-auto text-[#7fa8cc] tnum">{fmtMs(e.totalLatencyMs)}</span>
                  </div>
                )
              })}
            </div>
          </div>

          {/* 上游通道与熔断矩阵 */}
          <div className="lg:col-span-3 cyber-bracket border border-cyber-c/25 bg-[#06101c]/80 p-4 flex flex-col">
            <div className="text-[12px] tracking-[0.18em] text-[#6f93b8] mb-3">&gt; UPSTREAM_CHANNELS // CB</div>
            <div className="space-y-3 flex-1">
              {(ov?.channels ?? []).map((c) => {
                const st = STATE_VIEW[c.circuitBreakerState] ?? STATE_VIEW.DISABLED
                const cs = statMap.get(c.channelName)
                const fr = c.failureRate < 0 ? 0 : c.failureRate
                return (
                  <div key={c.channelName} className="border border-cyber-c/15 bg-[#040b14] p-2.5">
                    <div className="flex items-center justify-between gap-2 text-[12px]">
                      <span className="flex items-center gap-2 truncate">
                        <span className="size-2 shrink-0" style={{ background: st.color, boxShadow: `0 0 8px ${st.color}` }} />
                        <span className="truncate text-[#e2f1ff]">{c.channelName}</span>
                      </span>
                      <span className="text-[11px] font-bold" style={{ color: st.color }}>
                        {st.text}
                      </span>
                    </div>
                    <div className="mt-2 h-1 bg-[#0c1d30] overflow-hidden">
                      <div style={{ width: `${Math.max(2, fr)}%`, background: st.color }} className="h-full transition-all" />
                    </div>
                    <div className="mt-1.5 flex justify-between text-[11px] text-[#6f93b8] tnum">
                      <span>FAIL {c.failureRate < 0 ? '—' : `${fr.toFixed(1)}%`}</span>
                      <span>CALLS {fmtInt(cs?.requests)}</span>
                      <span>{cs ? fmtMs(cs.avgLatencyMs) : '—'}</span>
                    </div>
                  </div>
                )
              })}
            </div>
          </div>

          {/* 吞吐脉冲柱 + 治理层拦截统计 */}
          <div className="lg:col-span-3 cyber-bracket border border-cyber-c/25 bg-[#06101c]/80 p-4 flex flex-col justify-between gap-4">
            <div>
              <div className="text-[12px] tracking-[0.18em] text-[#6f93b8] mb-2.5">&gt; RPS_PULSE (10S BUCKETS)</div>
              <div className="flex items-end gap-1 h-24 border-b border-cyber-c/20 pb-1">
                {rpsSeries.map((v, i) => (
                  <div
                    key={i}
                    className="flex-1 bg-cyber-c/75 transition-all"
                    style={{
                      height: `${Math.max(6, (v / maxRps) * 100)}%`,
                      boxShadow: v > 0 ? '0 0 6px rgba(0,240,255,0.6)' : undefined,
                    }}
                    title={`${v} req/s`}
                  />
                ))}
              </div>
            </div>

            <div>
              <div className="text-[12px] tracking-[0.18em] text-[#6f93b8] mb-2">&gt; DEFENSE_INTERCEPTS</div>
              <div className="space-y-1.5 text-[12px]">
                {(['AUTH', 'ACL', 'GUARDRAIL', 'RATE_LIMIT', 'ROUTER'] as const).map((st) => {
                  const cnt = s?.blockedByStage?.[st] ?? 0
                  return (
                    <div key={st} className="flex items-center justify-between">
                      <span className="text-[#8fb8dc]">{STAGE_META[st].label}</span>
                      <span className={cnt > 0 ? 'text-cyber-m glow-m font-bold tnum' : 'text-[#4e6b88] tnum'}>{cnt}</span>
                    </div>
                  )
                })}
              </div>
            </div>
          </div>
        </section>
      </main>
    </div>
  )
}

function CyberKpi({ label, value, sub, cls }: { label: string; value: string; sub: string; cls: string }) {
  return (
    <div className="cyber-bracket border border-cyber-c/25 bg-cyber-c/[0.03] px-3.5 py-3">
      <div className="text-[11px] tracking-[0.18em] text-[#6f93b8]">{label}</div>
      <div className={`mt-1 text-[24px] font-bold leading-tight tnum ${cls}`}>{value}</div>
      <div className="mt-1 text-[11px] text-[#5b7a99] tnum truncate">{sub}</div>
    </div>
  )
}
