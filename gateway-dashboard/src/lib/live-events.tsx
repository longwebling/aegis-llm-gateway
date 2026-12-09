import { useQueryClient } from '@tanstack/react-query'
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { api, EVENT_STREAM_URL } from './api'
import type { LlmCallEvent } from './types'

type Status = 'connecting' | 'live' | 'down'
type Listener = (e: LlmCallEvent) => void

interface LiveEventsCtx {
  status: Status
  events: LlmCallEvent[]
  /** 订阅每条新事件（用于链路动画），返回取消函数 */
  subscribe: (fn: Listener) => () => void
  clear: () => void
}

const Ctx = createContext<LiveEventsCtx | null>(null)
const MAX_EVENTS = 200

/**
 * 全局唯一的 SSE 连接：
 *  - 首次加载拉取 /admin/metrics/recent 作为历史，再用 EventSource 接实时事件
 *  - EventSource 断开会按服务端 retry 自动重连
 *  - 新事件节流触发 summary / timeseries 重新拉取，KPI 近实时跳动
 */
export function LiveEventsProvider({ children }: { children: ReactNode }) {
  const qc = useQueryClient()
  const [status, setStatus] = useState<Status>('connecting')
  const [events, setEvents] = useState<LlmCallEvent[]>([])
  const listeners = useRef(new Set<Listener>())
  const lastInvalidate = useRef(0)

  useEffect(() => {
    let cancelled = false
    api
      .recent(100)
      .then((rows) => {
        if (!cancelled) setEvents((cur) => dedupe([...cur, ...rows]))
      })
      .catch(() => undefined)

    const es = new EventSource(EVENT_STREAM_URL)
    es.addEventListener('hello', () => setStatus('live'))
    es.addEventListener('heartbeat', () => setStatus('live'))
    es.addEventListener('call', (msg) => {
      const e = JSON.parse((msg as MessageEvent).data) as LlmCallEvent
      setStatus('live')
      setEvents((cur) => [e, ...cur].slice(0, MAX_EVENTS))
      listeners.current.forEach((fn) => fn(e))
      const now = Date.now()
      if (now - lastInvalidate.current > 800) {
        lastInvalidate.current = now
        qc.invalidateQueries({ queryKey: ['summary'] })
        qc.invalidateQueries({ queryKey: ['overview'] })
      }
    })
    es.onerror = () => setStatus(es.readyState === EventSource.CLOSED ? 'down' : 'connecting')
    return () => {
      cancelled = true
      es.close()
    }
  }, [qc])

  const subscribe = useCallback((fn: Listener) => {
    listeners.current.add(fn)
    return () => {
      listeners.current.delete(fn)
    }
  }, [])

  const clear = useCallback(() => setEvents([]), [])

  const value = useMemo(() => ({ status, events, subscribe, clear }), [status, events, subscribe, clear])
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}

function dedupe(list: LlmCallEvent[]) {
  const seen = new Set<string>()
  return list
    .filter((e) => {
      const k = `${e.traceId}-${e.timestamp}`
      if (seen.has(k)) return false
      seen.add(k)
      return true
    })
    .slice(0, MAX_EVENTS)
}

// eslint-disable-next-line react-refresh/only-export-components
export function useLiveEvents() {
  const ctx = useContext(Ctx)
  if (!ctx) throw new Error('useLiveEvents must be used within LiveEventsProvider')
  return ctx
}
