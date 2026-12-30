/** 按页面实例同步占用发送权，避免同一次 React 渲染前发生重复提交。 */
export function createChatSubmission() {
  let active: AbortController | undefined
  return {
    async submit(prompt: string, run: (signal: AbortSignal) => Promise<void>) {
      if (active || !prompt.trim()) return
      active = new AbortController()
      try {
        await run(active.signal)
      } finally {
        active = undefined
      }
    },
    cancel() {
      active?.abort()
    },
  }
}
