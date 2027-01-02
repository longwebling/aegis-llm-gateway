import * as RadixSelect from '@radix-ui/react-select'
import { Check, ChevronDown } from 'lucide-react'
import { cn } from '@/lib/utils'

export interface SelectOption {
  value: string
  label: string
  hint?: string
}

export function Select({
  value,
  onValueChange,
  options,
  label,
  placeholder,
  className,
  mono = false,
}: {
  value: string
  onValueChange: (val: string) => void
  options: SelectOption[]
  label: string
  placeholder?: string
  className?: string
  mono?: boolean
}) {
  return (
    <RadixSelect.Root value={value} onValueChange={onValueChange}>
      <RadixSelect.Trigger
        aria-label={label}
        className={cn(
          'inline-flex h-8 items-center justify-between gap-2 rounded-md border border-line bg-bg px-2.5 text-[13px] text-fg transition-colors hover:border-line-strong focus-ring data-[placeholder]:text-subtle',
          mono && 'font-mono text-[12.5px]',
          className,
        )}
      >
        <span className="truncate">
          <RadixSelect.Value placeholder={placeholder} />
        </span>
        <RadixSelect.Icon asChild>
          <ChevronDown className="size-3.5 shrink-0 text-muted" />
        </RadixSelect.Icon>
      </RadixSelect.Trigger>

      <RadixSelect.Portal>
        <RadixSelect.Content
          position="popper"
          sideOffset={4}
          className="z-50 max-w-[95vw] max-h-[var(--radix-select-content-available-height)] min-w-[var(--radix-select-trigger-width)] overflow-hidden rounded-lg border border-line-strong bg-panel p-1 shadow-[0_12px_32px_rgba(0,0,0,0.55)] data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95"
        >
          <RadixSelect.Viewport>
            {options.map((opt) => (
              <RadixSelect.Item
                key={opt.value}
                value={opt.value}
                className={cn(
                  'relative flex cursor-pointer select-none items-center justify-between gap-3 rounded-md py-1.5 pl-2.5 pr-7 text-[12.5px] text-fg outline-none transition-colors data-[highlighted]:bg-elevated data-[state=checked]:text-fg',
                  mono && 'font-mono text-[12px]',
                )}
              >
                <span className="truncate">
                  <RadixSelect.ItemText>{opt.label}</RadixSelect.ItemText>
                  {opt.hint && <span className="ml-2 text-[11px] text-subtle font-sans">{opt.hint}</span>}
                </span>
                <RadixSelect.ItemIndicator className="absolute right-2 inline-flex items-center text-accent-soft">
                  <Check className="size-3.5" />
                </RadixSelect.ItemIndicator>
              </RadixSelect.Item>
            ))}
          </RadixSelect.Viewport>
        </RadixSelect.Content>
      </RadixSelect.Portal>
    </RadixSelect.Root>
  )
}
