import { ArrowUpRight, ChevronLeft, ChevronRight, Maximize2, Minimize2 } from 'lucide-react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { BenchmarkSlideView } from '@/components/showcase/BenchmarkSlideView'
import { BorderlessCodePane } from '@/components/showcase/BorderlessCodePane'
import { HighlightAccordion } from '@/components/showcase/HighlightAccordion'
import { SHOWCASE_SLIDES } from '@/data/showcase-slides'
import { exitFullscreen, isFullscreen, toggleFullscreen, useFullscreenState } from '@/lib/fullscreen'
import { cn } from '@/lib/utils'

type SlideDirection = 'next' | 'prev'

interface LeavingSlide {
  idx: number
  openIndex: number | null
  direction: SlideDirection
  key: number
}

const SLIDE_DURATION_MS = 780
const DOTS_REVEAL_MS = 1800
const DEFAULT_REPO_URL = 'https://github.com/longwebling/aegis-llm-gateway'

export interface ShowcaseProps {
  /** 独立静态托管模式（如 GitHub Pages）：无控制台返回入口，左上角外链至 GitHub 仓库 */
  standalone?: boolean
  /** 控制台模式下退出演示回调 */
  onExit?: () => void
}

function SlideCanvas({
  idx,
  openIndex,
  onToggle,
  frozen = false,
}: {
  idx: number
  openIndex: number | null
  onToggle?: (itemIdx: number) => void
  frozen?: boolean
}) {
  const slide = SHOWCASE_SLIDES[idx]
  const isEvenSlide = idx % 2 === 1 // 第 2/4/6 页（0-based: 1, 3, 5）左码右文
  const activeHighlightLines =
    slide.kind === 'highlight' && openIndex !== null ? slide.items[openIndex]?.highlightLines ?? null : null

  if (slide.kind === 'benchmark') {
    return <BenchmarkSlideView eyebrow={slide.eyebrow} title={slide.title} summary={slide.summary} />
  }

  return (
    <div className="grid w-full max-w-[1380px] grid-cols-1 lg:grid-cols-12 items-center gap-8 lg:gap-12 max-h-[calc(100vh-120px)] overflow-y-auto lg:overflow-visible py-2">
      {/* 文字与手风琴区 */}
      <section className={cn('min-w-0 lg:col-span-5', isEvenSlide ? 'lg:order-2' : 'lg:order-1')}>
        <div className="text-[12px] font-medium uppercase tracking-[0.14em] text-[var(--dm-muted)]">
          {slide.eyebrow}
        </div>
        <h1 className="mt-3 text-[clamp(1.85rem,3vw,2.75rem)] font-medium leading-[1.14] tracking-[-0.02em] text-[var(--dm-fg)]">
          {slide.title}
        </h1>
        <p className="mt-4 mb-8 text-[15px] leading-[1.65] text-[var(--dm-muted)]">{slide.summary}</p>
        <HighlightAccordion
          items={slide.items}
          openIndex={openIndex}
          onToggle={(itemIdx) => !frozen && onToggle?.(itemIdx)}
        />
      </section>

      {/* 隐形无边框代码区 */}
      <section className={cn('min-w-0 lg:col-span-7', isEvenSlide ? 'lg:order-1' : 'lg:order-2')}>
        <BorderlessCodePane
          filePath={slide.filePath}
          language={slide.language}
          code={slide.code}
          highlightLines={activeHighlightLines}
          frozen={frozen}
        />
      </section>
    </div>
  )
}

export default function Showcase({ standalone = false, onExit }: ShowcaseProps) {
  const total = SHOWCASE_SLIDES.length
  const logoSrc = `${import.meta.env.BASE_URL}aegis.svg`
  const repoUrl = import.meta.env.VITE_REPO_URL || DEFAULT_REPO_URL

  const [slideIdx, setSlideIdx] = useState(0)
  const [openIndex, setOpenIndex] = useState<number | null>(0)
  const [enterDir, setEnterDir] = useState<SlideDirection | null>(null)
  const [enterKey, setEnterKey] = useState(0)
  const [leaving, setLeaving] = useState<LeavingSlide | null>(null)

  const [hoverBottom, setHoverBottom] = useState(false)
  const [dotsVisibleBySwitch, setDotsVisibleBySwitch] = useState(false)
  const fullscreen = useFullscreenState()

  const slideTimerRef = useRef<number | null>(null)
  const dotsTimerRef = useRef<number | null>(null)
  const transitionSeqRef = useRef(0)
  const wasFullscreenRef = useRef(fullscreen)
  const lastFsExitAtRef = useRef(0)

  // 在 fullscreenchange 事件中同步记录退出时间戳，防止极个别浏览器在退出全屏同帧派发 Escape 导致误连退
  useEffect(() => {
    const onFsChange = () => {
      const nowFs = isFullscreen()
      if (wasFullscreenRef.current && !nowFs) {
        lastFsExitAtRef.current = Date.now()
      }
      wasFullscreenRef.current = nowFs
    }
    document.addEventListener('fullscreenchange', onFsChange)
    document.addEventListener('webkitfullscreenchange', onFsChange)
    return () => {
      document.removeEventListener('fullscreenchange', onFsChange)
      document.removeEventListener('webkitfullscreenchange', onFsChange)
    }
  }, [])

  // 任何途径离开演示页面时自动退出系统全屏
  useEffect(() => () => exitFullscreen(), [])

  const flashBottomDots = useCallback(() => {
    setDotsVisibleBySwitch(true)
    if (dotsTimerRef.current !== null) window.clearTimeout(dotsTimerRef.current)
    dotsTimerRef.current = window.setTimeout(() => {
      setDotsVisibleBySwitch(false)
      dotsTimerRef.current = null
    }, DOTS_REVEAL_MS)
  }, [])

  const transitionTo = useCallback(
    (nextIdx: number, dir: SlideDirection) => {
      if (nextIdx === slideIdx) return
      const seq = ++transitionSeqRef.current
      setLeaving({ idx: slideIdx, openIndex, direction: dir, key: seq })
      setSlideIdx(nextIdx)
      setOpenIndex(0)
      setEnterDir(dir)
      setEnterKey(seq)
      flashBottomDots()

      if (slideTimerRef.current !== null) window.clearTimeout(slideTimerRef.current)
      slideTimerRef.current = window.setTimeout(() => {
        setLeaving(null)
        slideTimerRef.current = null
      }, SLIDE_DURATION_MS)
    },
    [flashBottomDots, openIndex, slideIdx],
  )

  const goPrev = useCallback(() => {
    transitionTo((slideIdx - 1 + total) % total, 'prev')
  }, [slideIdx, total, transitionTo])

  const goNext = useCallback(() => {
    transitionTo((slideIdx + 1) % total, 'next')
  }, [slideIdx, total, transitionTo])

  const goTo = useCallback(
    (idx: number) => {
      if (idx === slideIdx) return
      transitionTo(idx, idx > slideIdx ? 'next' : 'prev')
    },
    [slideIdx, transitionTo],
  )

  useEffect(() => {
    return () => {
      if (slideTimerRef.current !== null) window.clearTimeout(slideTimerRef.current)
      if (dotsTimerRef.current !== null) window.clearTimeout(dotsTimerRef.current)
    }
  }, [])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return
      if (e.key === 'ArrowLeft') {
        e.preventDefault()
        goPrev()
      } else if (e.key === 'ArrowRight') {
        e.preventDefault()
        goNext()
      } else if (standalone && (e.key === 'f' || e.key === 'F') && !e.metaKey && !e.ctrlKey && !e.altKey) {
        e.preventDefault()
        toggleFullscreen()
      } else if (e.key === 'Escape') {
        // 两段式退出：处于系统全屏或刚退出系统全屏的 300ms 内停留在演示页；窗口状态下再按 Esc 返回控制台
        if (standalone || !onExit) return
        if (isFullscreen() || Date.now() - lastFsExitAtRef.current < 300) return
        e.preventDefault()
        onExit()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [goNext, goPrev, onExit, standalone])

  const showDots = hoverBottom || dotsVisibleBySwitch
  const enterAnim =
    enterDir === 'next' ? 'animate-showcase-in-next' : enterDir === 'prev' ? 'animate-showcase-in-prev' : ''
  const leaveAnim =
    leaving?.direction === 'next' ? 'animate-showcase-out-next' : leaving?.direction === 'prev' ? 'animate-showcase-out-prev' : ''

  return (
    <div className="showcase-root font-showcase relative flex h-screen w-screen flex-col overflow-hidden select-none">
      {/* 极简顶栏（已去除右上角提示与页码，仅保留左上角返回/仓库入口） */}
      <header className="relative z-20 flex h-16 shrink-0 items-center px-6 md:px-12 lg:px-16">
        {standalone ? (
          <a
            href={repoUrl}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-2.5 text-[14px] text-[var(--dm-muted)] transition-colors hover:text-[var(--dm-fg)] outline-none focus-visible:text-[var(--dm-fg)]"
          >
            <img src={logoSrc} alt="" className="size-5 opacity-90" />
            <span className="font-medium text-[var(--dm-fg)]">Aegis</span>
            <span className="text-[var(--dm-subtle)]">/</span>
            <span className="inline-flex items-center gap-1">
              GitHub <ArrowUpRight className="size-3.5 opacity-75" />
            </span>
          </a>
        ) : (
          <button
            type="button"
            onClick={() => {
              exitFullscreen()
              onExit?.()
            }}
            className="inline-flex items-center gap-2.5 text-[14px] text-[var(--dm-muted)] transition-colors hover:text-[var(--dm-fg)] outline-none focus-visible:text-[var(--dm-fg)]"
          >
            <img src={logoSrc} alt="" className="size-5 opacity-90" />
            <span className="font-medium text-[var(--dm-fg)]">Aegis</span>
            <span className="text-[var(--dm-subtle)]">/</span>
            <span>返回控制台</span>
          </button>
        )}
      </header>

      {/* 右上角隐形悬停热区：平时完全不可见，鼠标移入时浮现系统全屏切换按钮 */}
      <div className="group fixed top-0 right-0 z-30 flex h-20 w-24 items-center justify-end pr-6 md:pr-10">
        <button
          type="button"
          onClick={() => toggleFullscreen()}
          aria-label={fullscreen ? '退出全屏 (F)' : '进入全屏 (F)'}
          title={fullscreen ? '退出全屏 (F)' : '进入全屏 (F)'}
          className="grid size-10 place-items-center rounded-full border border-[var(--dm-outline)] bg-[#18191d]/75 text-[var(--dm-fg)] backdrop-blur-md opacity-0 scale-95 transition-all duration-200 group-hover:opacity-100 group-hover:scale-100 focus-visible:opacity-100 focus-visible:scale-100 hover:bg-[rgba(230,234,240,0.12)] outline-none"
        >
          {fullscreen ? <Minimize2 className="size-4" /> : <Maximize2 className="size-4" />}
        </button>
      </div>

      {/* 左侧隐藏切换热区（仅鼠标移入时显现） */}
      <div className="group fixed inset-y-16 left-0 z-30 flex w-16 lg:w-24 items-center justify-center">
        <button
          type="button"
          onClick={goPrev}
          aria-label="上一页"
          className="grid size-11 place-items-center rounded-full border border-[var(--dm-outline)] bg-[#18191d]/75 text-[var(--dm-fg)] backdrop-blur-md opacity-0 scale-95 transition-all duration-200 group-hover:opacity-100 group-hover:scale-100 focus-visible:opacity-100 focus-visible:scale-100 hover:bg-[rgba(230,234,240,0.12)] outline-none"
        >
          <ChevronLeft className="size-5" />
        </button>
      </div>

      {/* 右侧隐藏切换热区（仅鼠标移入时显现） */}
      <div className="group fixed inset-y-16 right-0 z-30 flex w-16 lg:w-24 items-center justify-center">
        <button
          type="button"
          onClick={goNext}
          aria-label="下一页"
          className="grid size-11 place-items-center rounded-full border border-[var(--dm-outline)] bg-[#18191d]/75 text-[var(--dm-fg)] backdrop-blur-md opacity-0 scale-95 transition-all duration-200 group-hover:opacity-100 group-hover:scale-100 focus-visible:opacity-100 focus-visible:scale-100 hover:bg-[rgba(230,234,240,0.12)] outline-none"
        >
          <ChevronRight className="size-5" />
        </button>
      </div>

      {/* 主舞台：双页叠放实现 780ms 电影级同步推拉横滑 */}
      <main className="relative z-10 flex-1 min-h-0 overflow-hidden">
        {leaving && (
          <div
            key={`leave-${leaving.key}`}
            aria-hidden="true"
            className={cn(
              'pointer-events-none absolute inset-0 flex items-center justify-center px-6 md:px-14 lg:px-20 pb-8 will-change-transform',
              leaveAnim,
            )}
          >
            <SlideCanvas idx={leaving.idx} openIndex={leaving.openIndex} frozen />
          </div>
        )}

        <div
          key={`enter-${enterKey}`}
          className={cn(
            'absolute inset-0 flex items-center justify-center px-6 md:px-14 lg:px-20 pb-8 will-change-transform',
            enterAnim,
          )}
        >
          <SlideCanvas
            idx={slideIdx}
            openIndex={openIndex}
            onToggle={(idx) => setOpenIndex((cur) => (cur === idx ? null : idx))}
          />
        </div>
      </main>

      {/* 底部隐形悬停热区：平时隐藏，仅鼠标移入底部或切页后 1.8s 内以 DeepMind 毛玻璃胶囊浮现 */}
      <footer
        onMouseEnter={() => setHoverBottom(true)}
        onMouseLeave={() => setHoverBottom(false)}
        className="fixed inset-x-0 bottom-0 z-30 flex h-20 items-end justify-center pb-5"
      >
        <nav
          aria-label="演示页面目录"
          className={cn(
            'flex items-center gap-0.5 rounded-full border border-[var(--dm-outline)] bg-[#18191d]/75 px-3 py-1 backdrop-blur-md shadow-[0_8px_32px_rgba(0,0,0,0.45)] transition-all duration-300 ease-out focus-within:opacity-100 focus-within:translate-y-0',
            showDots ? 'opacity-100 translate-y-0 pointer-events-auto' : 'opacity-0 translate-y-2 pointer-events-none',
          )}
        >
          {SHOWCASE_SLIDES.map((s, idx) => {
            const active = idx === slideIdx
            return (
              <div key={s.id} className="flex items-center">
                {idx === total - 1 && (
                  <span className="mx-1.5 h-2.5 w-px bg-[var(--dm-outline)]" aria-hidden="true" />
                )}
                <button
                  type="button"
                  onClick={() => goTo(idx)}
                  aria-label={`跳转到第 ${idx + 1} 页：${s.shortTitle}`}
                  aria-current={active ? 'step' : undefined}
                  className="group relative flex items-center justify-center p-2 outline-none"
                >
                  {/* 悬浮页名提示 */}
                  <span className="pointer-events-none absolute -top-9 left-1/2 -translate-x-1/2 whitespace-nowrap rounded-full border border-[var(--dm-outline)] bg-[#212226]/95 px-2.5 py-1 text-[11px] text-[var(--dm-fg)] backdrop-blur-md opacity-0 transition-opacity duration-150 group-hover:opacity-100 group-focus-visible:opacity-100">
                    {String(idx + 1).padStart(2, '0')} · {s.shortTitle}
                  </span>
                  <span
                    className={cn(
                      'block h-1.5 rounded-full transition-all duration-300',
                      active
                        ? 'w-6 bg-[var(--dm-fg)]'
                        : 'w-1.5 bg-[#f8f9fc]/30 group-hover:bg-[#f8f9fc]/65',
                    )}
                  />
                </button>
              </div>
            )
          })}
        </nav>
      </footer>
    </div>
  )
}
