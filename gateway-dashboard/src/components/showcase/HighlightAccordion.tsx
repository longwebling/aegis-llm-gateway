import { Plus } from 'lucide-react'
import type { AccordionItem } from '@/data/showcase-slides'
import { cn } from '@/lib/utils'

interface HighlightAccordionProps {
  items: AccordionItem[]
  openIndex: number | null
  onToggle: (index: number) => void
}

/**
 * 字节官方演示风单开手风琴（DeepMind 暗色配色）：
 * - 任意时刻最多仅 1 个小标题展开；点击 B 自动关闭 A，再次点击已展开项则收起。
 * - 极细半透明水平分割线 + 右侧 + 符号平滑旋转。
 */
export function HighlightAccordion({ items, openIndex, onToggle }: HighlightAccordionProps) {
  return (
    <div className="border-t border-[var(--dm-divider)]">
      {items.map((item, idx) => {
        const isOpen = openIndex === idx
        return (
          <div key={item.id} className="border-b border-[var(--dm-divider)]">
            <button
              type="button"
              aria-expanded={isOpen}
              onClick={() => onToggle(idx)}
              className="group flex w-full items-center justify-between gap-4 py-5 text-left outline-none focus-visible:text-[var(--dm-fg)]"
            >
              <span
                className={cn(
                  'text-[18px] font-medium leading-[1.35] tracking-[-0.01em] transition-colors duration-200',
                  isOpen ? 'text-[var(--dm-fg)]' : 'text-[#f8f9fc]/80 group-hover:text-[var(--dm-fg)]',
                )}
              >
                {item.title}
              </span>
              <Plus
                className={cn(
                  'size-[18px] shrink-0 transition-transform duration-200',
                  isOpen
                    ? 'rotate-45 text-[var(--dm-fg)]'
                    : 'text-[var(--dm-muted)] group-hover:text-[var(--dm-fg)]',
                )}
              />
            </button>

            <div
              className={cn(
                'grid transition-[grid-template-rows,opacity] duration-300 ease-out',
                isOpen ? 'grid-rows-[1fr] opacity-100' : 'grid-rows-[0fr] opacity-0',
              )}
            >
              <div className="overflow-hidden">
                <p className="pb-5 pr-8 text-[15px] leading-[1.7] text-[var(--dm-muted)]">{item.detail}</p>
              </div>
            </div>
          </div>
        )
      })}
    </div>
  )
}
