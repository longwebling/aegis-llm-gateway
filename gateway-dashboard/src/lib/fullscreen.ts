import { useEffect, useState } from 'react'

type FullscreenDocument = Document & {
  webkitFullscreenElement?: Element | null
  webkitExitFullscreen?: () => Promise<void> | void
}

type FullscreenElement = HTMLElement & {
  webkitRequestFullscreen?: () => Promise<void> | void
}

export function isFullscreen(): boolean {
  if (typeof document === 'undefined') return false
  const doc = document as FullscreenDocument
  return Boolean(doc.fullscreenElement ?? doc.webkitFullscreenElement)
}

/**
 * 必须在用户交互手势（点击 / 按键）内同步调用，隐藏浏览器栏与操作系统任务栏。
 * 不支持或被浏览器安全策略拒绝时静默吞掉，绝不抛出未捕获 Promise 异常。
 */
export function enterFullscreen(): void {
  if (typeof document === 'undefined' || isFullscreen()) return
  const el = document.documentElement as FullscreenElement
  try {
    const res = el.requestFullscreen ? el.requestFullscreen() : el.webkitRequestFullscreen?.()
    if (res && typeof res.catch === 'function') {
      res.catch(() => undefined)
    }
  } catch {
    /* ignore unsupported / gesture-blocked environments */
  }
}

export function exitFullscreen(): void {
  if (typeof document === 'undefined' || !isFullscreen()) return
  const doc = document as FullscreenDocument
  try {
    const res = doc.exitFullscreen ? doc.exitFullscreen() : doc.webkitExitFullscreen?.()
    if (res && typeof res.catch === 'function') {
      res.catch(() => undefined)
    }
  } catch {
    /* ignore */
  }
}

export function toggleFullscreen(): void {
  if (isFullscreen()) {
    exitFullscreen()
  } else {
    enterFullscreen()
  }
}

export function useFullscreenState(): boolean {
  const [active, setActive] = useState(() => isFullscreen())

  useEffect(() => {
    const sync = () => setActive(isFullscreen())
    document.addEventListener('fullscreenchange', sync)
    document.addEventListener('webkitfullscreenchange', sync)
    return () => {
      document.removeEventListener('fullscreenchange', sync)
      document.removeEventListener('webkitfullscreenchange', sync)
    }
  }, [])

  return active
}
