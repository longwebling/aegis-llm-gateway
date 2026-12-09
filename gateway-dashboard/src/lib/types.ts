/** 与后端 com.aegis.gateway.observability.event.LlmCallEvent 对齐 */
export type Stage = 'AUTH' | 'ACL' | 'GUARDRAIL' | 'CACHE' | 'RATE_LIMIT' | 'ROUTER' | 'UPSTREAM'

export const BLOCKING_STAGES: Stage[] = ['AUTH', 'ACL', 'GUARDRAIL', 'RATE_LIMIT', 'ROUTER']

export interface LlmCallEvent {
  traceId: string
  tenantId: number | null
  logicalModel: string
  actualChannel: string
  httpStatus: number
  streamMode: boolean
  ttftMs: number
  totalLatencyMs: number
  promptTokens: number
  completionTokens: number
  costAmount: number
  cacheHit: boolean
  errorMsg: string | null
  timestamp: string
  stage: Stage
  errorCode: string | null
  success?: boolean
}

export interface Summary {
  totalRequests: number
  successRequests: number
  successRate: number
  cacheHitRequests: number
  cacheHitRate: number
  avgTtftMs: number
  avgTotalLatencyMs: number
  p50LatencyMs: number
  p95LatencyMs: number
  requestsPerSecond: number
  totalPromptTokens: number
  totalCompletionTokens: number
  totalTokens: number
  totalCostAmount: number
  blockedRequests: number
  blockedByStage: Partial<Record<Stage, number>>
  requestsByModel: Record<string, number>
}

export interface TimeSeries {
  stepSeconds: number
  timestamps: number[]
  requests: number[]
  success: number[]
  errors: number[]
  cacheHits: number[]
  blocked: number[]
  tokens: number[]
  rps: number[]
  p50LatencyMs: number[]
  p95LatencyMs: number[]
  avgTtftMs: number[]
}

export type CircuitState = 'CLOSED' | 'OPEN' | 'HALF_OPEN' | 'DISABLED' | 'FORCED_OPEN' | 'METRICS_ONLY'

export interface ChannelConfig {
  channelName: string
  providerType: string
  actualModel: string
  weight: number
  inputPricePer1k: number
  outputPricePer1k: number
  circuitBreakerState: CircuitState
  failureRate: number
  slowCallRate: number
  bufferedCalls: number
  failedCalls: number
  notPermittedCalls: number
}

export interface RouteConfig {
  logicalModel: string
  strategy: string
  primaryChannels: string[]
  fallbackChannels: string[]
  enableCache: boolean
  timeoutMs: number
}

export interface ConfigOverview {
  authEnabled: boolean
  rateLimitMode: string
  semanticCacheEnabled: boolean
  guardrailEnabled: boolean
  routes: RouteConfig[]
  channels: ChannelConfig[]
}

export interface ChannelStat {
  channelName: string
  requests: number
  errors: number
  errorRate: number
  avgLatencyMs: number
  tokens: number
  costAmount: number
  lastSeenEpochMs: number
}
