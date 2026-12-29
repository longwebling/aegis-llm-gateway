import type { ChannelStat, ConfigOverview, LlmCallEvent, Summary, TimeSeries } from './types'

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url, { headers: { Accept: 'application/json' } })
  if (!res.ok) throw new Error(`${res.status} ${res.statusText} — ${url}`)
  return res.json() as Promise<T>
}

async function post(url: string): Promise<void> {
  const res = await fetch(url, { method: 'POST' })
  if (!res.ok) throw new Error(`${res.status} ${res.statusText} — ${url}`)
}

export const api = {
  summary: (windowSec?: number) =>
    getJson<Summary>(windowSec ? `/admin/metrics/summary?window=${windowSec}` : '/admin/metrics/summary'),
  timeseries: (windowSec: number, stepSec: number) =>
    getJson<TimeSeries>(`/admin/metrics/timeseries?window=${windowSec}&step=${stepSec}`),
  recent: (limit = 100) => getJson<LlmCallEvent[]>(`/admin/metrics/recent?limit=${limit}`),
  channels: () => getJson<ChannelStat[]>('/admin/metrics/channels'),
  overview: () => getJson<ConfigOverview>('/admin/config/overview'),
  resetMetrics: () => post('/admin/metrics/reset'),
  clearCache: () => post('/admin/cache/clear'),
}

export const EVENT_STREAM_URL = '/admin/events/stream'

export interface ChatOptions {
  model: string
  apiKey: string
  prompt: string
  stream: boolean
  noCache?: boolean
  signal?: AbortSignal
  onDelta?: (text: string) => void
}

export interface ChatResult {
  status: number
  traceId: string
  cache: string
  ttftMs: number | null
  totalMs: number
  content: string
  error?: string
}

/** 调用网关 /v1/chat/completions，支持 SSE 增量解析 */
export async function chat(opts: ChatOptions): Promise<ChatResult> {
  const start = performance.now()
  const res = await fetch('/v1/chat/completions', {
    method: 'POST',
    signal: opts.signal,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${opts.apiKey}`,
      ...(opts.noCache ? { 'X-Aegis-No-Cache': 'true' } : {}),
    },
    body: JSON.stringify({
      model: opts.model,
      stream: opts.stream,
      temperature: 0.1,
      messages: [{ role: 'user', content: opts.prompt }],
    }),
  })
  const base = {
    status: res.status,
    traceId: res.headers.get('X-Trace-Id') ?? '-',
    cache: res.headers.get('X-Aegis-Cache') ?? '-',
  }

  if (!res.ok) {
    const text = await res.text()
    let error = text
    try {
      error = JSON.parse(text)?.error?.code ?? text
    } catch {
      /* not json */
    }
    return { ...base, ttftMs: null, totalMs: Math.round(performance.now() - start), content: text, error }
  }

  if (!opts.stream || !res.body) {
    const json = await res.json()
    const content: string = json?.choices?.[0]?.message?.content ?? JSON.stringify(json, null, 2)
    opts.onDelta?.(content)
    const totalMs = Math.round(performance.now() - start)
    return { ...base, ttftMs: totalMs, totalMs, content }
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let content = ''
  let ttftMs: number | null = null
  let finished = false
  const result = (error?: string): ChatResult => ({
    ...base, ttftMs, totalMs: Math.round(performance.now() - start), content, error,
  })
  try {
    for (;;) {
      const packet = await reader.read().catch(error => {
        if (opts.signal?.aborted) throw error
        return null
      })
      if (!packet) return result('MID_STREAM_ERROR')
      const { done, value } = packet
      buffer += decoder.decode(value, { stream: !done })
      const frames = buffer.split(/\r?\n\r?\n/)
      if (!done) buffer = frames.pop() ?? ''
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/)
        const isError = lines.some(line => /^event:\s*error\s*$/.test(line))
        const payload = lines.filter(line => line.startsWith('data:'))
          .map(line => line.slice(5).trimStart()).join('\n').trim()
        if (isError && !payload) return result('MID_STREAM_ERROR')
        if (!payload) continue
        if (payload === '[DONE]') return result()
        let chunk
        try {
          chunk = JSON.parse(payload)
        } catch {
          return result(isError ? 'MID_STREAM_ERROR' : 'INVALID_STREAM_CHUNK')
        }
        if (isError || chunk?.error) return result(chunk?.error?.code || 'MID_STREAM_ERROR')
        const choice = chunk?.choices?.[0]
        if (choice?.finish_reason) finished = true
        const delta = choice?.delta?.content
        if (typeof delta === 'string' && delta) {
          if (ttftMs === null) ttftMs = Math.round(performance.now() - start)
          content += delta
          opts.onDelta?.(delta)
        }
      }
      if (done) return result(finished ? undefined : 'INCOMPLETE_STREAM')
    }
  } finally {
    reader.releaseLock()
  }
}
