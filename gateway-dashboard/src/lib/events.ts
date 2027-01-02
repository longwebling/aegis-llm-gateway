import type { LlmCallEvent, Stage } from './types'

export const stages: Stage[] = ['AUTH', 'ACL', 'GUARDRAIL', 'CACHE', 'RATE_LIMIT', 'ROUTER', 'UPSTREAM']
export type StatusFilter = 'all' | 'ok' | 'err'

export function eventId(e: LlmCallEvent) {
  return e.traceId + ':' + e.timestamp
}

export function findCall(rows: LlmCallEvent[], traceId?: string) {
  if (!traceId || traceId === '-') return
  return rows.find((e) => e.traceId === traceId)
}

export function outcome(e: LlmCallEvent) {
  const failed = e.success === false || e.httpStatus < 200 || e.httpStatus >= 300 || !!e.errorCode
  if (!failed) return { label: e.cacheHit ? '缓存命中' : '成功', tone: 'ok' }
  if (e.errorCode === 'CLIENT_CANCELLED') return { label: '客户端取消', tone: 'warn' }
  if (e.errorCode === 'MID_STREAM_ERROR') return { label: '流式中断', tone: 'bad' }
  if (e.stage === 'RATE_LIMIT') {
    const label =
      e.errorCode === 'RPM_LIMIT_EXCEEDED'
        ? '每分钟请求数超限'
        : e.errorCode === 'TPM_LIMIT_EXCEEDED'
          ? '每分钟 Token 数超限'
          : '网关限流'
    return { label, tone: 'warn' }
  }
  if (e.stage === 'UPSTREAM') return { label: '上游失败', tone: 'bad' }
  if (e.stage === 'CACHE') return { label: '缓存异常', tone: 'bad' }
  return { label: '网关拦截', tone: 'warn' }
}

export function filterCalls(rows: LlmCallEvent[], selected: Stage[], status: StatusFilter, query: string) {
  const needle = query.trim().toLowerCase()
  return rows.filter((e) => {
    if (selected.length && !selected.includes(e.stage)) return false
    if (status !== 'all' && (status === 'ok') !== (outcome(e).tone === 'ok')) return false
    return (
      !needle ||
      [e.traceId, e.logicalModel, e.actualChannel, e.errorCode, e.httpStatus].join(' ').toLowerCase().includes(needle)
    )
  })
}
