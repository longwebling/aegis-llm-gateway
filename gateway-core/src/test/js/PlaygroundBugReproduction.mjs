// 使用支持直接加载 TypeScript 的 Node，在项目根目录执行：
// node --test gateway-core/src/test/js/PlaygroundBugReproduction.mjs
import assert from 'node:assert/strict'
import test from 'node:test'
import { chat } from '../../../../gateway-dashboard/src/lib/api.ts'

async function readReply(t, tail) {
  const text = 'data: {"choices":[{"delta":{"content":"abc"}}]}\n\n'
  t.mock.method(globalThis, 'fetch', async () => new Response(text + tail, {
    headers: { 'Content-Type': 'text/event-stream' },
  }))
  const result = await chat({ model: 'm', apiKey: 'mock', prompt: 'Hello', stream: true })
  assert.equal(result.status, 200)
  assert.equal(result.content, 'abc')
  return result
}

test('对照组：正常 DONE 后返回完整正文', async t => {
  const result = await readReply(t, 'data: [DONE]\n\n')
  assert.equal(result.error, undefined)
})

test('F1：HTTP 200 后收到流中错误，应保留正文并返回错误码', async t => {
  const result = await readReply(t,
    'event: error\ndata: {"error":{"code":"MID_STREAM_ERROR","message":"Upstream interrupted mid-stream"}}\n\n')
  assert.equal(result.error, 'MID_STREAM_ERROR')
})

test('F1：正文后直接 EOF 应提示回答不完整', async t => {
  const result = await readReply(t, '')
  assert.equal(result.error, 'INCOMPLETE_STREAM')
})

test('F1：正常 finish_reason 后可以没有 DONE', async t => {
  const result = await readReply(t, 'data: {"choices":[{"delta":{},"finish_reason":"stop"}]}\r\n\r\n')
  assert.equal(result.error, undefined)
})
