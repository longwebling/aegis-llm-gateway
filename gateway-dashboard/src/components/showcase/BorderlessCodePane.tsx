import { Highlight } from 'prism-react-renderer'
import { useEffect, useRef, useState } from 'react'
import { Prism, SHOWCASE_CODE_THEME } from '@/lib/prism-setup'
import { cn } from '@/lib/utils'

interface BorderlessCodePaneProps {
  filePath: string
  language: 'java' | 'lua'
  code: string
  highlightLines: [number, number] | null
  /** 仅用于滑出中的旧页，冻结滚动与交互 */
  frozen?: boolean
}

/**
 * 隐形无边框代码展示窗：
 * - 背景与页面完全同色（#121317），无实体边框/阴影，仅靠上下渐隐遮罩融入页面；
 * - 支持鼠标滚轮自由滚动；
 * - 使用容器内部 scrollTo 居中目标行，避免横滑切页动画期间干扰外层视口；
 * - 鼠标悬停代码区时自动恢复非聚焦行可读性，方便自由浏览上下文。
 */
export function BorderlessCodePane({ filePath, language, code, highlightLines, frozen = false }: BorderlessCodePaneProps) {
  const scrollRef = useRef<HTMLDivElement>(null)
  const lineRefs = useRef<Record<number, HTMLDivElement | null>>({})
  const mountedCodeRef = useRef<string | null>(null)
  const [hovering, setHovering] = useState(false)

  const start = highlightLines?.[0] ?? -1
  const end = highlightLines?.[1] ?? -1
  const hasFocus = start > 0 && end >= start

  useEffect(() => {
    if (!hasFocus) return
    const container = scrollRef.current
    const target = end - start > 18 ? start : Math.floor((start + end) / 2)
    const el = lineRefs.current[target]
    if (!container || !el) return

    const isInitialMount = mountedCodeRef.current !== code
    mountedCodeRef.current = code

    const top = Math.max(0, el.offsetTop - container.clientHeight / 2 + el.offsetHeight / 2)
    if (isInitialMount || frozen) {
      container.scrollTop = top
      return
    }
    container.scrollTo({ top, behavior: 'smooth' })
  }, [code, frozen, hasFocus, start, end])

  return (
    <div
      className="flex flex-col min-w-0 select-text"
      onMouseEnter={() => !frozen && setHovering(true)}
      onMouseLeave={() => setHovering(false)}
    >
      {/* 极简仓库路径元信息，不做窗口镀铬 */}
      <div className="mb-3 flex items-center justify-between gap-3 px-2 font-mono text-[12px] text-[var(--dm-subtle)]">
        <span className="truncate" title={filePath}>
          {filePath}
        </span>
        <span className="shrink-0 uppercase tracking-[0.14em]">{language}</span>
      </div>

      {/* 无边框可滚动代码区：上下 28px 渐隐融入 #121317 */}
      <div ref={scrollRef} className="showcase-code-scroll relative h-[min(60vh,540px)] overflow-y-auto overflow-x-hidden">
        <Highlight prism={Prism} theme={SHOWCASE_CODE_THEME} code={code.trim()} language={language}>
          {({ tokens, getLineProps, getTokenProps }) => (
            <pre className="py-7 font-mono text-[12.5px] leading-[1.72] tnum bg-transparent">
              {tokens.map((line, i) => {
                const lineNo = i + 1
                const active = hasFocus && lineNo >= start && lineNo <= end
                const dimmed = hasFocus && !active
                const { key: _lineKey, ...lineProps } = getLineProps({ line })
                void _lineKey
                return (
                  <div
                    key={lineNo}
                    ref={(node) => {
                      lineRefs.current[lineNo] = node
                    }}
                    {...lineProps}
                    className={cn(
                      'flex items-start px-2.5 transition-[opacity,background-color,border-color] duration-300 border-l-2',
                      active
                        ? 'border-[#f8f9fc]/60 bg-[#f8f9fc]/[0.035] opacity-100'
                        : 'border-transparent',
                      dimmed && (hovering ? 'opacity-75' : 'opacity-35'),
                    )}
                  >
                    <span className="w-7 shrink-0 select-none pr-3 text-right text-[11.5px] text-[var(--dm-subtle)]/70">
                      {lineNo}
                    </span>
                    <span className="min-w-0 flex-1 whitespace-pre-wrap break-words">
                      {line.map((token, k) => {
                        const { key: _tokenKey, ...tokenProps } = getTokenProps({ token })
                        void _tokenKey
                        return <span key={k} {...tokenProps} />
                      })}
                    </span>
                  </div>
                )
              })}
            </pre>
          )}
        </Highlight>
      </div>
    </div>
  )
}
