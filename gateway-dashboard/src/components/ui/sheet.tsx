import * as Dialog from '@radix-ui/react-dialog'
import { X } from 'lucide-react'
import type { ReactNode } from 'react'

export function Sheet({
  open,
  onOpenChange,
  title,
  description,
  returnTo,
  children,
}: {
  open: boolean
  onOpenChange: (o: boolean) => void
  title: string
  description?: string
  returnTo?: HTMLElement | null
  children: ReactNode
}) {
  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-40 bg-black/45 data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=closed]:animate-out data-[state=closed]:fade-out-0" />
        <Dialog.Content
          onCloseAutoFocus={(event) => {
            event.preventDefault()
            const target = returnTo?.isConnected
              ? returnTo
              : document.querySelector<HTMLElement>('[data-focus-fallback]')
            target?.focus({ preventScroll: true })
            target?.scrollIntoView({ block: 'nearest' })
          }}
          className="fixed right-0 top-0 z-50 h-full w-full max-w-[540px] border-l border-line-strong bg-panel  outline-none data-[state=open]:animate-in data-[state=open]:slide-in-from-right data-[state=closed]:animate-out data-[state=closed]:slide-out-to-right duration-200 flex flex-col"
        >
          <div className="flex items-start justify-between gap-4 border-b border-line px-5 py-4">
            <div className="min-w-0">
              <Dialog.Title className="font-display text-[15px] font-semibold tracking-[-0.015em] text-fg">
                {title}
              </Dialog.Title>
              {description && (
                <Dialog.Description className="mt-0.5 text-[12px] text-muted font-mono truncate">
                  {description}
                </Dialog.Description>
              )}
            </div>
            <Dialog.Close
              aria-label="关闭"
              className="rounded-md border border-transparent p-1.5 text-muted hover:border-line hover:bg-elevated hover:text-fg focus-ring transition-colors"
            >
              <X className="size-4" />
            </Dialog.Close>
          </div>
          <div className="flex-1 overflow-y-auto px-5 py-5">{children}</div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
