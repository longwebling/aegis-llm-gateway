import { Badge } from '@/components/ui/primitives'
import { STAGE_META } from '@/lib/format'
import type { LlmCallEvent } from '@/lib/types'

export function StatusBadge({ status }: { status: number }) {
  const tone = status >= 200 && status < 300 ? 'ok' : status === 429 ? 'warn' : 'bad'
  return (
    <Badge tone={tone} className="font-mono text-[11px] px-1.5">
      {status}
    </Badge>
  )
}

export function StageBadge({ e }: { e: Pick<LlmCallEvent, 'stage' | 'httpStatus'> }) {
  const meta = STAGE_META[e.stage]
  return (
    <span className="inline-flex items-center gap-1.5 text-[12px] text-muted whitespace-nowrap">
      <span className="size-1.5 rounded-full shrink-0" style={{ background: meta.color }} />
      {meta.label}
    </span>
  )
}
