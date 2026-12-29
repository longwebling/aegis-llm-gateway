import { cva, type VariantProps } from 'class-variance-authority'
import { Slot } from '@radix-ui/react-slot'
import { forwardRef, type ButtonHTMLAttributes, type HTMLAttributes, type ReactNode } from 'react'
import { cn } from '@/lib/utils'

/* ---------------- Card ---------------- */
export function Card({ className, ...props }: HTMLAttributes<HTMLDivElement>) {
  return <div className={cn('panel', className)} {...props} />
}

export function CardHeader({
  title,
  hint,
  right,
  bordered = true,
  className,
}: {
  title: string
  hint?: string
  right?: ReactNode
  bordered?: boolean
  className?: string
}) {
  return (
    <div
      className={cn(
        'flex items-center justify-between gap-3 px-5 py-3.5',
        bordered && 'border-b border-line',
        className,
      )}
    >
      <div className="min-w-0">
        <div className="font-display text-[13.5px] font-semibold tracking-[-0.01em] text-fg">{title}</div>
        {hint && <div className="mt-0.5 text-[12px] text-muted truncate">{hint}</div>}
      </div>
      {right && <div className="shrink-0">{right}</div>}
    </div>
  )
}

/* ---------------- Preline StatStrip ---------------- */
export function StatStrip({ className, children }: { className?: string; children: ReactNode }) {
  return (
    <div
      className={cn(
        'panel grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 divide-y sm:divide-y-0 lg:divide-x divide-line overflow-hidden',
        className,
      )}
    >
      {children}
    </div>
  )
}

export function StatCell({
  label,
  value,
  badge,
  sub,
  className,
  children,
}: {
  label: string
  value: ReactNode
  badge?: ReactNode
  sub?: ReactNode
  className?: string
  children?: ReactNode
}) {
  return (
    <div className={cn('flex flex-col px-5 py-4 min-w-0 sm:border-b lg:border-b-0 border-line last:border-b-0', className)}>
      <div className="flex items-center justify-between gap-2">
        <span className="text-[12px] font-medium text-muted">{label}</span>
        {badge}
      </div>
      <div className="mt-2 font-display text-[28px] font-semibold leading-none tracking-[-0.03em] text-fg tnum">
        {value}
      </div>
      {sub && <div className="mt-2 text-[12px] text-muted tnum">{sub}</div>}
      {children}
    </div>
  )
}

/* ---------------- Button ---------------- */
const buttonVariants = cva(
  'inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-md text-[12.5px] font-medium transition-colors focus-ring disabled:pointer-events-none disabled:opacity-50 [&_svg]:size-3.5 [&_svg]:shrink-0',
  {
    variants: {
      variant: {
        default: 'bg-elevated border border-line text-fg hover:bg-[#252826] hover:border-line-strong',
        primary:
          'bg-accent text-fg border border-accent-soft/45 hover:bg-[#007341] hover:border-accent-soft/70 shadow-[inset_0_1px_0_0_rgba(255,255,255,0.1)]',
        ghost: 'text-muted hover:text-fg hover:bg-elevated/80 border border-transparent',
        danger: 'bg-bad/10 text-bad border border-bad/30 hover:bg-bad/15',
      },
      size: {
        sm: 'h-7 px-2.5 text-[12px]',
        md: 'h-8 px-3',
        icon: 'h-8 w-8',
      },
    },
    defaultVariants: { variant: 'default', size: 'md' },
  },
)

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement>, VariantProps<typeof buttonVariants> {
  asChild?: boolean
}

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(({ className, variant, size, asChild, ...props }, ref) => {
  const Comp = asChild ? Slot : 'button'
  return <Comp ref={ref} className={cn(buttonVariants({ variant, size }), className)} {...props} />
})
Button.displayName = 'Button'

/* ---------------- Badge ---------------- */
const badgeVariants = cva(
  'inline-flex items-center gap-1.5 rounded-md border px-2 py-0.5 text-[11.5px] font-medium leading-4 whitespace-nowrap',
  {
    variants: {
      tone: {
        neutral: 'bg-elevated/80 text-muted border-line',
        accent: 'bg-accent/25 text-accent-soft border-accent-soft/30',
        ok: 'bg-ok/10 text-ok border-ok/25',
        warn: 'bg-warn/10 text-warn border-warn/25',
        bad: 'bg-bad/10 text-bad border-bad/25',
        info: 'bg-info/10 text-info border-info/25',
      },
    },
    defaultVariants: { tone: 'neutral' },
  },
)

export function Badge({
  className,
  tone,
  ...props
}: HTMLAttributes<HTMLSpanElement> & VariantProps<typeof badgeVariants>) {
  return <span className={cn(badgeVariants({ tone }), className)} {...props} />
}

/* ---------------- Dot ---------------- */
export function StatusDot({ color, pulse }: { color: string; pulse?: boolean }) {
  return (
    <span className="relative inline-flex size-1.5 shrink-0">
      {pulse && <span className="absolute inset-0 rounded-full animate-pulse-ring" style={{ background: color }} />}
      <span className="relative inline-flex size-1.5 rounded-full" style={{ background: color }} />
    </span>
  )
}

/* ---------------- Segmented ---------------- */
export function Segmented<T extends string>({
  value,
  onChange,
  options,
}: {
  value: T
  onChange: (v: T) => void
  options: { value: T; label: string }[]
}) {
  return (
    <div className="inline-flex rounded-md border border-line bg-bg p-0.5">
      {options.map((o) => (
        <button
          key={o.value}
          type="button"
          onClick={() => onChange(o.value)}
          className={cn(
            'h-6 rounded-[4px] px-2.5 text-[12px] font-medium transition-colors focus-ring',
            value === o.value
              ? 'bg-elevated text-fg border border-line-strong/80'
              : 'border border-transparent text-muted hover:text-fg',
          )}
        >
          {o.label}
        </button>
      ))}
    </div>
  )
}

/* ---------------- Empty ---------------- */
export function Empty({ title, hint }: { title: string; hint?: string }) {
  return (
    <div className="flex flex-col items-center justify-center py-10 text-center">
      <div className="text-[13px] font-medium text-muted">{title}</div>
      {hint && <div className="text-[12px] text-subtle mt-1">{hint}</div>}
    </div>
  )
}
