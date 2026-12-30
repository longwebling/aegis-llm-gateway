import assert from 'node:assert/strict'
import test from 'node:test'
import { createChatSubmission } from '../../../../gateway-dashboard/src/lib/chat-submission.ts'

test('按钮与快捷键同时触发也只执行一次，结束后可再次发送', async () => {
  const submission = createChatSubmission()
  const gate = Promise.withResolvers()
  const sent = []
  const first = submission.submit('hello', async () => {
    sent.push('first')
    await gate.promise
  })
  await submission.submit('hello', async () => sent.push('duplicate'))
  gate.resolve()
  await first
  await submission.submit('hello', async () => sent.push('next'))
  assert.deepEqual(sent, ['first', 'next'])
})

test('空白输入不发请求，异常结束会释放发送状态，离开页面会取消正在进行的请求', async () => {
  const submission = createChatSubmission()
  await submission.submit('   ', async () => assert.fail('空白消息不应提交'))
  await assert.rejects(submission.submit('first', async () => { throw new Error('offline') }), /offline/)
  let signal
  const pending = submission.submit('next', async current => {
    signal = current
    await new Promise(resolve => current.addEventListener('abort', resolve, { once: true }))
  })
  submission.cancel()
  await pending
  assert.equal(signal.aborted, true)
})
