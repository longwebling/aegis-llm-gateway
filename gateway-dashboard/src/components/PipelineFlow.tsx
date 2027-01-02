import { Database, Gauge, KeyRound, Monitor, Network, ShieldCheck, SlidersHorizontal } from 'lucide-react'
import { useEffect, useRef } from 'react'
import { cbMeta } from './ChannelTable'
import { outcome, stages } from '@/lib/events'
import { useLiveEvents } from '@/lib/live-events'
import type { ChannelConfig, LlmCallEvent, Stage } from '@/lib/types'

const nodes = [
  ['客户端', Monitor],
  ['鉴权', KeyRound],
  ['模型权限', SlidersHorizontal],
  ['安全护栏', ShieldCheck],
  ['语义缓存', Database],
  ['限流', Gauge],
  ['路由', Network],
] as const
const route = nodes.length - 1
const center = (i: number) => (i + 0.5) * 100
const branch = (y: number) => ' C760 80 705 ' + y + ' 820 ' + y
const channelY = (i: number, n: number) => 80 + ((i - (n - 1) / 2) * 130) / Math.max(4, n - 1)

export function PipelineFlow({
  channels,
  selected,
  blocked,
}: {
  channels: ChannelConfig[]
  selected?: LlmCallEvent | null
  blocked?: Partial<Record<Stage, number>>
}) {
  const { subscribe } = useLiveEvents()
  const flow = useRef<HTMLDivElement>(null)
  const dots = useRef<SVGGElement>(null)
  const currentChannels = useRef(channels)
  useEffect(() => {
    currentChannels.current = channels
  }, [channels])
  const count = channels.length
  const end = selected ? Math.min(route, stages.indexOf(selected.stage) + 1) : -1
  const result = selected && outcome(selected)

  // The diagram is a schematic. Only the end stage and actual channel come from the event.
  useEffect(() => {
    if (selected) return
    const layer = dots.current
    const motion = window.matchMedia('(prefers-reduced-motion: reduce)')
    const unsubscribe = subscribe((e) => {
      if (!layer || document.hidden || motion.matches) return
      const index = stages.indexOf(e.stage) + 1
      const hit = flow.current?.querySelector<HTMLElement>('[data-node="' + Math.min(route, index) + '"]')
      const color = e.cacheHit && outcome(e).tone === 'ok' ? 'var(--info)' : 'var(--' + outcome(e).tone + ')'
      hit?.animate([{ color: 'hsl(' + color + ')' }, { color: 'inherit' }], 1050)
      if (!layer.ownerSVGElement?.clientWidth) return
      const ch =
        e.stage === 'UPSTREAM' ? currentChannels.current.findIndex((c) => c.channelName === e.actualChannel) : -1
      const path = 'M50 80 H' + center(Math.min(index, route)) + (ch < 0 ? '' : branch(channelY(ch, count)))
      const dot = document.createElementNS('http://www.w3.org/2000/svg', 'circle')
      dot.setAttribute('r', '5')
      dot.setAttribute('fill', 'hsl(' + color + ')')
      const move = document.createElementNS(dot.namespaceURI!, 'animateMotion') as SVGAnimateMotionElement
      move.setAttribute('path', path)
      move.setAttribute('dur', 0.15 + index * 0.12 + 's')
      move.setAttribute('begin', 'indefinite')
      move.addEventListener('endEvent', () => dot.remove(), { once: true })
      dot.append(move)
      if (layer.childElementCount >= 40) layer.firstElementChild?.remove()
      layer.append(dot)
      move.beginElement()
    })
    return () => {
      unsubscribe()
      layer?.replaceChildren()
    }
  }, [count, selected, subscribe])

  return (
    <div className="flow" ref={flow} style={{ minHeight: Math.max(142, count * 30 + 14) }}>
      <svg className="flow-lines" viewBox="0 0 820 160" preserveAspectRatio="none" aria-hidden="true">
        <path d="M50 80H650" />
        {selected && <path className="traced" d={'M50 80H' + center(end)} />}
        {channels.map((c, i) => {
          const active = selected?.stage === 'UPSTREAM' && selected.actualChannel === c.channelName
          const open = ['OPEN', 'FORCED_OPEN'].includes(c.circuitBreakerState)
          return (
            <path
              key={c.channelName}
              d={'M650 80' + branch(channelY(i, count))}
              className={active ? 'traced' : open ? 'broken' : ''}
            />
          )
        })}
        <g ref={dots} />
      </svg>
      <ol className="steps">
        {nodes.map(([label, Icon], i) => {
          const stopped = end === i && selected?.stage !== 'UPSTREAM'
          const n = blocked?.[stages[i - 1]]
          return (
            <li key={label} data-node={i} className={stopped ? result?.tone : end >= i ? 'visited' : ''}>
              <span>
                <Icon size={19} strokeWidth={1.65} />
              </span>
              <div>{label}</div>
              {stopped ? (
                <small>
                  {selected?.httpStatus} · {selected?.cacheHit ? '命中' : '结束'}
                </small>
              ) : (
                !selected && !!n && <small className="text-warn">{n} 次拦截</small>
              )}
            </li>
          )
        })}
      </ol>
      <div className="upstreams">
        {!count && <span>暂无通道信息</span>}
        {channels.map((c, i) => {
          const meta = cbMeta(c.circuitBreakerState)
          const active = selected?.stage === 'UPSTREAM' && selected.actualChannel === c.channelName
          return (
            <div
              key={c.channelName}
              style={{ top: channelY(i, count) / 1.6 + '%' }}
              title={c.channelName + ' · ' + meta.label}
              className={active ? result?.tone : ''}
            >
              <i style={{ backgroundColor: meta.color }} />
              <span>{c.channelName}</span>
            </div>
          )
        })}
      </div>
    </div>
  )
}
