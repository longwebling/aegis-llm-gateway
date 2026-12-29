import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'
import { Sparkline } from './charts'

export function KpiCard({
  label,
  value,
  unit,
  sub,
  spark,
  sparkColor,
  className,
  children,
}: {
  label: string
  value: ReactNode
  unit?: string
  sub?: ReactNode
  spark?: number[]
  sparkColor?: string
  className?: string
  children?: ReactNode
}) {
  return (
    <div className={cn('panel flex flex-col p-5 min-w-0', className)}>
      <div className="label">{label}</div>
      <div className="mt-2 flex items-baseline gap-1">
        <span className="font-display text-[28px] font-semibold leading-none tracking-[-0.03em] tnum">{value}</span>
        {unit && <span className="text-[13px] text-muted">{unit}</span>}
      </div>
      {sub && <div className="mt-2 text-[12px] text-muted tnum">{sub}</div>}
      {children}
      {spark && spark.length > 1 && (
        <div className="mt-auto pt-2 -mx-1">
          <Sparkline values={spark} color={sparkColor} />
        </div>
      )}
    </div>
  )
}
