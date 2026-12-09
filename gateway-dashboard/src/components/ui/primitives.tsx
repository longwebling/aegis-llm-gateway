import { cva, type VariantProps } from 'class-variance-authority'
import { Slot } from '@radix-ui/react-slot'
import { forwardRef, type ButtonHTMLAttributes, type HTMLAttributes } from 'react'
import { cn } from '@/lib/utils'

/* ---------------- Card ---------------- */
export function Card({ className, ...props }: HTMLAttributes<HTMLDivElement>) {
  return <div className={cn('panel', className)} {...props} />
}

export function CardHeader({
  title,
  hint,
  right,
  className,
}: {
  title: string
  hint?: string
  right?: React.ReactNode
  className?: string
}) {
  return (
    <div className={cn('flex items-center justify-between gap-3 px-4 pt-3.5 pb-2', className)}>
      <div className="min-w-0">
        <div className="text-[13px] font-medium text-fg">{title}</div>
        {hint && <div className="text-[12px] text-subtle truncate">{hint}</div>}
      </div>
      {right}
    </div>
  )
}

/* ---------------- Button ---------------- */
const buttonVariants = cva(
  'inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-md text-[13px] font-medium transition-colors focus-ring disabled:pointer-events-none disabled:opacity-50 [&_svg]:size-3.5 [&_svg]:shrink-0',
  {
    variants: {
      variant: {
        default: 'bg-elevated border border-line text-fg hover:bg-line/70 hover:border-subtle/50',
        primary: 'bg-accent text-white hover:bg-accent/90 shadow-[0_0_0_1px_hsl(var(--accent-soft)/.4)_inset]',
        ghost: 'text-muted hover:text-fg hover:bg-elevated',
        danger: 'bg-bad/10 text-bad border border-bad/25 hover:bg-bad/15',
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
const badgeVariants = cva('inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[12px] font-medium leading-4 whitespace-nowrap', {
  variants: {
    tone: {
      neutral: 'bg-elevated text-muted border border-line',
      accent: 'bg-accent/15 text-accent-soft',
      ok: 'bg-ok/12 text-ok',
      warn: 'bg-warn/12 text-warn',
      bad: 'bg-bad/12 text-bad',
      info: 'bg-info/12 text-info',
    },
  },
  defaultVariants: { tone: 'neutral' },
})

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
    <span className="relative inline-flex size-2 shrink-0">
      {pulse && <span className="absolute inset-0 rounded-full animate-pulse-ring" style={{ background: color }} />}
      <span className="relative inline-flex size-2 rounded-full" style={{ background: color }} />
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
          onClick={() => onChange(o.value)}
          className={cn(
            'h-6 rounded px-2.5 text-[12px] transition-colors focus-ring',
            value === o.value ? 'bg-elevated text-fg shadow-sm' : 'text-muted hover:text-fg',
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
      <div className="text-[13px] text-muted">{title}</div>
      {hint && <div className="text-[12px] text-subtle mt-1">{hint}</div>}
    </div>
  )
}
