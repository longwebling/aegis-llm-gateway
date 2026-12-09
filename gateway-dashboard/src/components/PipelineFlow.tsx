import { useEffect, useMemo, useRef, useState } from 'react'
import { useLiveEvents } from '@/lib/live-events'
import { STAGE_META } from '@/lib/format'
import type { ChannelConfig, LlmCallEvent, Stage } from '@/lib/types'

/**
 * 实时请求链路：每条 SSE 调用事件生成一个数据包，按真实执行顺序穿过各治理层，
 * 止步于事件的 stage（拦截/缓存命中），或抵达实际服务的上游通道。
 */

type NodeKey = 'CLIENT' | Exclude<Stage, 'UPSTREAM'>
const NODES: { key: NodeKey; label: string; short: string }[] = [
  { key: 'CLIENT', label: '客户端', short: 'Client' },
  { key: 'AUTH', label: STAGE_META.AUTH.label, short: 'Auth' },
  { key: 'ACL', label: STAGE_META.ACL.label, short: 'ACL' },
  { key: 'GUARDRAIL', label: STAGE_META.GUARDRAIL.label, short: 'Guard' },
  { key: 'CACHE', label: STAGE_META.CACHE.label, short: 'Cache' },
  { key: 'RATE_LIMIT', label: '限流', short: 'Limit' },
  { key: 'ROUTER', label: '路由 / 熔断', short: 'Router' },
]

export interface PipelineTheme {
  line: string
  node: string
  nodeStroke: string
  text: string
  strong: string
  accent: string
  cache: string
  ok: string
  bad: string
  warn: string
  glow: boolean
  rx: number
  font?: string
}

// eslint-disable-next-line react-refresh/only-export-components
export const LINEAR_THEME: PipelineTheme = {
  line: '#24262a',
  node: '#121314',
  nodeStroke: '#2b2d31',
  text: '#8a8f98',
  strong: '#e6e8ea',
  accent: '#7c86f0',
  cache: '#4cb782',
  ok: '#4cb782',
  bad: '#eb5757',
  warn: '#f2c94c',
  glow: false,
  rx: 8,
}

// eslint-disable-next-line react-refresh/only-export-components
export const CYBER_THEME: PipelineTheme = {
  line: 'rgba(0,240,255,.28)',
  node: '#061422',
  nodeStroke: 'rgba(0,240,255,.75)',
  text: '#7fa8cc',
  strong: '#cfe8ff',
  accent: '#00f0ff',
  cache: '#ff2bd6',
  ok: '#39ff14',
  bad: '#ff2b5e',
  warn: '#ffd400',
  glow: true,
  rx: 2,
  font: '"JetBrains Mono", ui-monospace, monospace',
}

interface Packet {
  id: number
  pts: [number, number][]
  cum: number[]
  total: number
  color: string
  born: number
  travelMs: number
  endKind: 'blocked' | 'cache' | 'ok' | 'fail'
  tag?: string
  hit?: boolean
}

const W = 1040
const NODE_W = 78
const NODE_H = 36
const SPEED = 0.62 // viewBox 单位 / ms
const HOLD_MS = 650
const MAX_PACKETS = 40

export function PipelineFlow({
  channels,
  blockedByStage,
  theme = LINEAR_THEME,
  idleHint = true,
}: {
  channels: Pick<ChannelConfig, 'channelName' | 'circuitBreakerState'>[]
  blockedByStage?: Partial<Record<Stage, number>>
  theme?: PipelineTheme
  idleHint?: boolean
}) {
  const { subscribe } = useLiveEvents()
  const packets = useRef<Packet[]>([])
  const nodeHits = useRef<Record<string, { t: number; color: string }>>({})
  const seq = useRef(0)
  const raf = useRef<number | null>(null)
  const [, setFrame] = useState(0)
  const [lastEventAt, setLastEventAt] = useState(0)

  const channelCount = channels.length
  const H = Math.max(210, channelCount * 46 + 70)
  const midY = H / 2 - 8

  const layout = useMemo(() => {
    const x0 = 54
    const xRouter = 655
    const gap = (xRouter - x0) / (NODES.length - 1)
    const nodeX = NODES.map((_, i) => x0 + i * gap)
    const chX = 820
    const chGap = channelCount > 1 ? Math.min(48, (H - 70) / (channelCount - 1)) : 0
    const chTop = midY - (chGap * (channelCount - 1)) / 2
    const chY = Array.from({ length: channelCount }, (_, i) => chTop + i * chGap)
    return { nodeX, xRouter, chX, chY }
  }, [channelCount, H, midY])

  const branchPath = (y: number) => {
    const { xRouter, chX } = layout
    const sx = xRouter + NODE_W / 2
    return `M${sx},${midY} C${sx + 70},${midY} ${chX - 90},${y} ${chX - 10},${y}`
  }

  const sampleBranch = (y: number): [number, number][] => {
    const { xRouter, chX } = layout
    const p0: [number, number] = [xRouter + NODE_W / 2, midY]
    const p1: [number, number] = [p0[0] + 70, midY]
    const p2: [number, number] = [chX - 90, y]
    const p3: [number, number] = [chX - 10, y]
    const out: [number, number][] = []
    for (let i = 1; i <= 16; i++) {
      const t = i / 16
      const u = 1 - t
      out.push([
        u * u * u * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t * t * t * p3[0],
        u * u * u * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t * t * t * p3[1],
      ])
    }
    return out
  }

  // 订阅实时事件 -> 生成数据包
  useEffect(() => {
    const spawn = (e: LlmCallEvent) => {
      const { nodeX, xRouter, chY } = layout
      let stopIdx: number
      let endKind: Packet['endKind']
      let color: string
      let channelIdx = -1

      if (e.stage === 'UPSTREAM') {
        channelIdx = channels.findIndex((c) => c.channelName === e.actualChannel)
        stopIdx = NODES.length - 1
        const ok = e.httpStatus >= 200 && e.httpStatus < 300
        endKind = ok ? 'ok' : 'fail'
        color = ok ? theme.accent : theme.bad
      } else if (e.stage === 'CACHE') {
        stopIdx = NODES.findIndex((n) => n.key === 'CACHE')
        endKind = 'cache'
        color = theme.cache
      } else {
        stopIdx = NODES.findIndex((n) => n.key === e.stage)
        endKind = 'blocked'
        color = theme.bad
      }

      const pts: [number, number][] = nodeX.slice(0, stopIdx + 1).map((x) => [x, midY])
      if (channelIdx >= 0) {
        pts[pts.length - 1] = [xRouter + NODE_W / 2, midY]
        pts.push(...sampleBranch(chY[channelIdx]))
      }
      const cum = [0]
      for (let i = 1; i < pts.length; i++) {
        cum.push(cum[i - 1] + Math.hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1]))
      }
      const total = cum[cum.length - 1]
      packets.current.push({
        id: ++seq.current,
        pts,
        cum,
        total,
        color,
        born: performance.now(),
        travelMs: Math.max(250, total / SPEED),
        endKind,
        tag: endKind === 'blocked' ? (e.errorCode ?? e.stage) : undefined,
      })
      if (packets.current.length > MAX_PACKETS) packets.current.splice(0, packets.current.length - MAX_PACKETS)
      setLastEventAt(Date.now())
      start()
    }

    const tick = () => {
      const now = performance.now()
      packets.current = packets.current.filter((p) => {
        const age = now - p.born
        if (age >= p.travelMs && !p.hit) {
          p.hit = true
          const end = p.endKind === 'ok' || p.endKind === 'fail' ? `ch-${p.pts[p.pts.length - 1][1]}` : `n-${p.pts[p.pts.length - 1][0]}`
          nodeHits.current[end] = { t: now, color: p.color }
        }
        return age < p.travelMs + HOLD_MS
      })
      setFrame((f) => (f + 1) % 1_000_000)
      if (packets.current.length > 0) {
        raf.current = requestAnimationFrame(tick)
      } else {
        raf.current = null
      }
    }
    const start = () => {
      if (raf.current == null) raf.current = requestAnimationFrame(tick)
    }

    const unsub = subscribe(spawn)
    return () => {
      unsub()
      if (raf.current != null) cancelAnimationFrame(raf.current)
      raf.current = null
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [subscribe, layout, channels, theme])

  const now = performance.now()
  const glowFilter = (c: string, r = 6) => (theme.glow ? { filter: `drop-shadow(0 0 ${r}px ${c})` } : undefined)
  const stateColor = (s: string) => (s === 'OPEN' || s === 'FORCED_OPEN' ? theme.bad : s === 'HALF_OPEN' ? theme.warn : theme.ok)
  const idle = idleHint && Date.now() - lastEventAt > 8000 && packets.current.length === 0

  return (
    <div className="relative w-full">
      <svg viewBox={`0 0 ${W} ${H}`} className="w-full h-auto select-none" style={{ fontFamily: theme.font }}>
        {/* 主干与分支 */}
        <line x1={layout.nodeX[0]} y1={midY} x2={layout.xRouter} y2={midY} stroke={theme.line} strokeWidth={2} />
        {channels.map((c, i) => {
          const open = c.circuitBreakerState === 'OPEN' || c.circuitBreakerState === 'FORCED_OPEN'
          return (
            <path
              key={c.channelName}
              d={branchPath(layout.chY[i])}
              fill="none"
              stroke={open ? theme.bad : theme.line}
              strokeOpacity={open ? 0.7 : 1}
              strokeWidth={2}
              strokeDasharray={open ? '5 5' : undefined}
            />
          )
        })}

        {/* 治理节点 */}
        {NODES.map((n, i) => {
          const x = layout.nodeX[i]
          const hit = nodeHits.current[`n-${x}`]
          const active = hit && now - hit.t < 700
          const blocked = blockedByStage?.[n.key as Stage]
          return (
            <g key={n.key}>
              {active && (
                <rect
                  x={x - NODE_W / 2 - 4}
                  y={midY - NODE_H / 2 - 4}
                  width={NODE_W + 8}
                  height={NODE_H + 8}
                  rx={theme.rx + 3}
                  fill="none"
                  stroke={hit.color}
                  strokeWidth={2}
                  opacity={1 - (now - hit.t) / 700}
                  style={glowFilter(hit.color, 10)}
                />
              )}
              <rect
                x={x - NODE_W / 2}
                y={midY - NODE_H / 2}
                width={NODE_W}
                height={NODE_H}
                rx={theme.rx}
                fill={theme.node}
                stroke={active ? hit.color : theme.nodeStroke}
                strokeWidth={1.5}
                style={theme.glow ? glowFilter(theme.nodeStroke, 4) : undefined}
              />
              <text x={x} y={midY + 4.5} textAnchor="middle" fontSize={13} fontWeight={600} fill={theme.strong}>
                {n.short}
              </text>
              <text x={x} y={midY + NODE_H / 2 + 20} textAnchor="middle" fontSize={12} fill={theme.text}>
                {n.label}
              </text>
              {blocked ? (
                <text x={x} y={midY + NODE_H / 2 + 37} textAnchor="middle" fontSize={12} fill={n.key === 'CACHE' ? theme.cache : theme.bad}>
                  {n.key === 'CACHE' ? '' : `拦截 ${blocked}`}
                </text>
              ) : null}
            </g>
          )
        })}

        {/* 上游通道 */}
        {channels.map((c, i) => {
          const y = layout.chY[i]
          const color = stateColor(c.circuitBreakerState)
          const hit = nodeHits.current[`ch-${y}`]
          const active = hit && now - hit.t < 700
          return (
            <g key={c.channelName}>
              {active && (
                <circle cx={layout.chX} cy={y} r={8 + ((now - hit.t) / 700) * 12} fill="none" stroke={hit.color} strokeWidth={2} opacity={1 - (now - hit.t) / 700} />
              )}
              <circle cx={layout.chX} cy={y} r={7} fill={color} style={glowFilter(color, 6)} />
              <text x={layout.chX + 16} y={y + 4.5} fontSize={13} fill={theme.strong}>
                {c.channelName}
              </text>
            </g>
          )
        })}

        {/* 数据包 */}
        {packets.current.map((p) => {
          const age = now - p.born
          const d = Math.min(p.total, age * SPEED)
          let k = 1
          while (k < p.cum.length - 1 && p.cum[k] < d) k++
          const seg = p.cum[k] - p.cum[k - 1] || 1
          const t = Math.min(1, Math.max(0, (d - p.cum[k - 1]) / seg))
          const x = p.pts[k - 1][0] + (p.pts[k][0] - p.pts[k - 1][0]) * t
          const y = p.pts[k - 1][1] + (p.pts[k][1] - p.pts[k - 1][1]) * t
          const arrived = age >= p.travelMs
          const fade = arrived ? Math.max(0, 1 - (age - p.travelMs) / HOLD_MS) : Math.min(1, age / 120)
          return (
            <g key={p.id} opacity={fade}>
              <circle cx={x} cy={y} r={5} fill={p.color} style={glowFilter(p.color, 7)} />
              {arrived && p.endKind === 'blocked' && (
                <g>
                  <text x={x} y={y - NODE_H / 2 - 10} textAnchor="middle" fontSize={12} fontWeight={600} fill={theme.bad}>
                    ✕ {p.tag}
                  </text>
                </g>
              )}
              {arrived && p.endKind === 'cache' && (
                <text x={x} y={y - NODE_H / 2 - 10} textAnchor="middle" fontSize={12} fontWeight={600} fill={theme.cache}>
                  HIT
                </text>
              )}
            </g>
          )
        })}
      </svg>
      {idle && (
        <div className="pointer-events-none absolute inset-x-0 top-2 flex justify-center">
          <span className="rounded-full border border-line bg-bg/80 px-3 py-1 text-[12px] text-subtle backdrop-blur" style={{ fontFamily: theme.font }}>
            等待流量… 去 Playground 发个请求或启动演示流量
          </span>
        </div>
      )}
    </div>
  )
}

export function PipelineLegend({ theme = LINEAR_THEME }: { theme?: PipelineTheme }) {
  const items = [
    { c: theme.accent, t: '上游成功' },
    { c: theme.cache, t: '缓存命中回放' },
    { c: theme.bad, t: '拦截 / 失败' },
  ]
  return (
    <div className="flex flex-wrap items-center gap-4 text-[12px]" style={{ color: theme.text, fontFamily: theme.font }}>
      {items.map((i) => (
        <span key={i.t} className="inline-flex items-center gap-1.5">
          <span className="size-2 rounded-full" style={{ background: i.c }} />
          {i.t}
        </span>
      ))}
      <span className="inline-flex items-center gap-1.5">
        <svg width="18" height="4">
          <line x1="0" y1="2" x2="18" y2="2" stroke={theme.bad} strokeWidth="2" strokeDasharray="4 3" />
        </svg>
        熔断 OPEN
      </span>
    </div>
  )
}
