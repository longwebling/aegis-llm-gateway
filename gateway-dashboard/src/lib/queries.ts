import { useQuery } from '@tanstack/react-query'
import { createContext, useContext } from 'react'
import { api } from './api'

export type RangeKey = '15m' | '1h'
export const RANGES: Record<RangeKey, { window: number; step: number; label: string }> = {
  '15m': { window: 900, step: 10, label: '15 分钟' },
  '1h': { window: 3600, step: 30, label: '1 小时' },
}

export const RangeContext = createContext<{ range: RangeKey; setRange: (r: RangeKey) => void }>({
  range: '15m',
  setRange: () => undefined,
})
export const useRange = () => useContext(RangeContext)

export function useSummary() {
  const { range } = useRange()
  const r = RANGES[range]
  return useQuery({
    queryKey: ['summary', range],
    queryFn: () => api.summary(r.window),
    refetchInterval: 3000,
    placeholderData: (prev) => prev,
  })
}

export const useOverview = () => useQuery({ queryKey: ['overview'], queryFn: api.overview, refetchInterval: 5000 })

export const useChannelStats = () =>
  useQuery({ queryKey: ['channel-stats'], queryFn: api.channels, refetchInterval: 5000 })

export function useTimeSeries() {
  const { range } = useRange()
  const r = RANGES[range]
  return useQuery({
    queryKey: ['timeseries', range],
    queryFn: () => api.timeseries(r.window, r.step),
    refetchInterval: 5000,
    placeholderData: (prev) => prev,
  })
}
