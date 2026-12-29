import type { Stage } from './types'

export const fmtInt = (n: number | undefined | null) => (n ?? 0).toLocaleString('en-US')

export const fmtCompact = (n: number | undefined | null) =>
  Intl.NumberFormat('en-US', { notation: 'compact', maximumFractionDigits: 1 }).format(n ?? 0)

export const fmtPct = (ratio: number | undefined | null, digits = 1) => `${((ratio ?? 0) * 100).toFixed(digits)}%`

export const fmtMs = (ms: number | undefined | null) => {
  if (ms == null || ms < 0) return '—'
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${Math.round(ms)}ms`
}

export const fmtUsd = (n: number | undefined | null, digits = 4) => `$${Number(n ?? 0).toFixed(digits)}`

export const fmtTime = (iso: string | number) =>
  new Date(iso).toLocaleTimeString('zh-CN', { hour12: false })

export const shortId = (id: string | null | undefined, n = 10) => (id ? id.slice(0, n) : '—')

export const STAGE_META: Record<Stage, { label: string; short: string; color: string }> = {
  AUTH: { label: '鉴权', short: 'Auth', color: '#fb923c' },
  ACL: { label: '模型 ACL', short: 'ACL', color: '#a1a1aa' },
  GUARDRAIL: { label: '安全护栏', short: 'Guard', color: '#e5484d' },
  CACHE: { label: '语义缓存', short: 'Cache', color: '#2dd4bf' },
  RATE_LIMIT: { label: 'RPM/TPM 限流', short: 'Limit', color: '#f5a524' },
  ROUTER: { label: '路由', short: 'Route', color: '#60a5fa' },
  UPSTREAM: { label: '上游', short: 'LLM', color: '#3ecf8e' },
}
