// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, afterEach } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSessionUtils from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSessionUtils,
  '../../utils/debugStorage.js': debugStorage
})

/** A stand-in EventSource: records the listeners and lets a test emit. */
class FakeEventSource {
  constructor (url) {
    this.url = url
    this.listeners = {}
    this.closed = false
    FakeEventSource.opened.push(this)
  }

  addEventListener (kind, handler) {
    this.listeners[kind] = handler
  }

  emit (kind, data) {
    if (this.listeners[kind]) this.listeners[kind]({ data: JSON.stringify(data) })
  }

  fail () {
    if (this.onerror) this.onerror()
  }

  close () {
    this.closed = true
  }
}
FakeEventSource.opened = []

/** The page as openDebugSession / startRun see it: a SCRIPT API with the drawer open. */
function pageWith (ticketAnswer) {
  const data = common.data.call({ $t: key => key })
  const page = Object.assign({}, data, common.methods, {
    $t: key => key,
    $message: vi.fn(), $alert: vi.fn(), $router: { push: vi.fn() }, $route: { query: {} },
    $refs: {},
    createParam: Object.assign({}, data.createParam, { engine: 'SCRIPT', dataSourceId: 4, id: 1 }),
    inputParams: [], outputParams: [], debugParams: [], debugHistory: [],
    showDebugDrawer: true
  })
  page.$http = vi.fn(config => {
    if (config.url.endsWith('/debug/session')) {
      return Promise.resolve({ data: { code: 0, data: { sessionId: 's1' } } })
    }
    if (config.url.endsWith('/events/ticket')) {
      return ticketAnswer ? Promise.resolve({ data: { code: 0, data: { ticket: ticketAnswer } } }) : Promise.resolve({ data: { code: 0 } })
    }
    return Promise.resolve({ data: { code: 0, data: { events: [], seq: 0, state: 'RUNNING' } } })
  })
  page.pollTrace = vi.fn()
  return page
}

afterEach(() => {
  FakeEventSource.opened = []
  delete global.EventSource
})

describe('the trace as a stream (round 3, C3): the ticket, the events, the poll behind it', () => {
  it('opens the stream with the ticket in the query and the last seq as after', async () => {
    global.EventSource = FakeEventSource
    const page = pageWith('t1')
    await page.openDebugSession()
    expect(page.traceStream).toBeTruthy()
    const source = FakeEventSource.opened[0]
    expect(source.url, 'a fresh session reads from the start').toBe('/datapoly/manager/api/v1/assignment/debug/session/s1/events/stream?ticket=t1&after=0')
    expect(debugSessionUtils.streamUrl('s 1', 't&2', 3)).toBe(
      '/datapoly/manager/api/v1/assignment/debug/session/s%201/events/stream?ticket=t%262&after=3')
    for (const kind of debugSessionUtils.STREAM_EVENT_KINDS) {
      expect(source.listeners[kind], kind).toBeTypeOf('function')
    }
    expect(source.listeners.state).toBeTypeOf('function')
  })

  it('merges the events as they come, follows the last step, and closes on the terminal state', async () => {
    global.EventSource = FakeEventSource
    const page = pageWith('t1')
    page.highlightTraceLine = vi.fn()
    await page.openDebugSession()
    const source = FakeEventSource.opened[0]
    source.emit('step', { seq: 1, kind: 'step', line: 3 })
    source.emit('sql', { seq: 2, kind: 'sql', text: 'select 1' })
    expect(page.traceEvents.map(e => e.seq)).toEqual([1, 2])
    expect(page.traceSeq).toBe(2)
    expect(page.highlightTraceLine).toHaveBeenLastCalledWith(3)
    source.emit('done', { seq: 3, kind: 'done' })
    source.emit('state', { state: 'DONE' })
    expect(page.traceState).toBe('DONE')
    expect(page.traceStream).toBeNull()
    expect(source.closed).toBe(true)
  })

  it('does not poll while the stream reads, and hands over to the poll after two failed reopens', async () => {
    global.EventSource = FakeEventSource
    const page = pageWith('t1')
    await page.openDebugSession()
    page.traceState = 'RUNNING'
    page.handleExecuteDebug = vi.fn()
    // the run: with the stream open, the poll is not started
    expect(page.traceStream).toBeTruthy()
    expect(page.pollTrace).toHaveBeenCalledTimes(0)
    // failure one and two: a fresh ticket each time, resuming after the last seq
    FakeEventSource.opened[0].emit('step', { seq: 1, kind: 'step', line: 1 })
    FakeEventSource.opened[0].fail()
    await Promise.resolve()
    await Promise.resolve()
    expect(FakeEventSource.opened.length).toBe(2)
    expect(FakeEventSource.opened[1].url).toContain('after=1')
    FakeEventSource.opened[1].fail()
    await Promise.resolve()
    await Promise.resolve()
    expect(FakeEventSource.opened.length).toBe(3)
    FakeEventSource.opened[2].fail()
    await Promise.resolve()
    await Promise.resolve()
    expect(page.pollTrace).toHaveBeenCalledTimes(1)
    expect(page.traceStream).toBeNull()
  })

  it('reads by poll when there is no EventSource or no ticket', async () => {
    const noBrowser = pageWith('t1')
    expect(await noBrowser.openDebugSession()).toBeNull()
    expect(noBrowser.pollTrace).toHaveBeenCalledTimes(0)
    global.EventSource = FakeEventSource
    const noTicket = pageWith(null)
    await noTicket.openDebugSession()
    expect(noTicket.traceStream).toBeNull()
    expect(FakeEventSource.opened.length).toBe(0)
  })
})
