import { test } from 'node:test'
import assert from 'node:assert/strict'
import { outcome, findCall, filterCalls, eventId } from '../src/lib/events.ts'

const blocked = {
  traceId: 'ab12',
  timestamp: 't1',
  stage: 'RATE_LIMIT',
  httpStatus: 429,
  errorCode: 'RPM_LIMIT_EXCEEDED',
  actualChannel: null,
}
const remote = { ...blocked, timestamp: 't2', stage: 'UPSTREAM', errorCode: null, actualChannel: 'primary' }
const interrupted = { ...remote, traceId: 'cd34', httpStatus: 200, success: false, errorCode: 'MID_STREAM_ERROR' }
const cached = { traceId: 'ef56', httpStatus: 200, stage: 'CACHE', cacheHit: true, logicalModel: 'fast-chat' }
const rows = [cached, interrupted, remote, blocked]

test('distinguish local limits, upstream 429 and interrupted streams', () => {
  assert.equal(outcome(blocked).label, '每分钟请求数超限')
  assert.equal(outcome(remote).label, '上游失败')
  assert.equal(outcome(interrupted).tone, 'bad')
  assert.equal(outcome(cached).label, '缓存命中')
  assert.notEqual(eventId(remote), eventId(blocked))
})
test('combine stage, outcome and case-insensitive search', () => {
  assert.deepEqual(filterCalls(rows, ['UPSTREAM'], 'err', ' PRIMARY '), [interrupted, remote])
  assert.deepEqual(filterCalls(rows, [], 'ok', ''), [cached])
  assert.deepEqual(filterCalls(rows, ['RATE_LIMIT'], 'all', 'rpm'), [blocked])
  assert.deepEqual(filterCalls(rows, ['CACHE'], 'all', 'fast'), [cached])
})
test('an absent trace must never select an unrelated event', () => {
  assert.equal(findCall([{ traceId: '-' }], '-'), undefined)
  assert.equal(findCall(rows, undefined), undefined)
  assert.equal(findCall(rows, 'cd34'), interrupted)
})

test('an upstream cancellation is not a provider failure', () => {
  assert.equal(outcome({ ...remote, httpStatus: 499, errorCode: 'CLIENT_CANCELLED' }).label, '客户端取消')
  assert.equal(outcome(interrupted).label, '流式中断')
})
