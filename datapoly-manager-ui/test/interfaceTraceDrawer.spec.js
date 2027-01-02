// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSession from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSession,
  '../../utils/debugStorage.js': debugStorage
})

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

/** The page as the debug drawer sees it, with the three session requests answered by fakes. */
function pageWith (engine, answers) {
  const data = common.data.call({ $t: key => key })
  const page = Object.assign({}, data, common.methods, {
    $t: (key, args) => key + (args ? ':' + JSON.stringify(args) : ''),
    $alert: vi.fn(),
    $message: vi.fn(),
    $router: { push: vi.fn() },
    $route: { query: {} },
    outputParams: [],
    inputParams: [],
    debugParams: [],
    createParam: { engine, dataSourceId: 4, namingStrategy: 'CAMEL_CASE', formatMap: [], dollarAllowed: false },
    $refs: {
      sqlEditors: { queryContent: () => ['select 1'] },
      scriptEditer: {
        queryContent: () => ["def a = 1\nreturn a"],
        highlightLine: vi.fn(),
        markRuntimeError: vi.fn()
      },
      graphqlEditer: { queryContent: () => ['{ a }'] }
    }
  })
  page.$http = vi.fn(request => {
    const url = request.url
    if (/debug\/session$/.test(url)) {
      return Promise.resolve(answers.open || { data: { code: 0, data: { sessionId: 's-1' } } })
    }
    if (/\/events$/.test(url)) {
      return Promise.resolve(answers.events ? answers.events(request) : { data: { code: 0, data: { state: 'DONE', seq: 0, truncated: false, events: [] } } })
    }
    if (/\/stop$/.test(url)) {
      return Promise.resolve({ data: { code: 0, data: { stopping: true, state: 'RUNNING' } } })
    }
    if (/assignment\/debug$/.test(url)) {
      return Promise.resolve(answers.run || { data: { code: 0, data: { answer: 1, logs: '', types: [] } } })
    }
    return Promise.resolve({ data: { code: 0 } })
  })
  return page
}

const callsTo = (page, pattern) => page.$http.mock.calls.map(c => c[0]).filter(r => pattern.test(r.url))

describe('the debug drawer: the trace of a SCRIPT run', () => {
  it('shows the trace tab, the state line and the stop button only for a SCRIPT run with a session', () => {
    expect(source).toMatch(/<el-tab-pane v-if="debugSessionId"\s*:label="\$t\('common2\.traceTab'\)"/)
    expect(source).toMatch(/v-if="debugSessionId && traceState === 'RUNNING'"[\s\S]*?@click="handleStopDebug"/)
    expect(source).toMatch(/@close="handleDebugDrawerClose"/)
    const data = common.data.call({ $t: key => key })
    expect(data.debugSessionId).toBeNull()
    expect(data.traceEvents).toEqual([])
    expect(data.traceState).toBeNull()
  })

  it('opens a session when the drawer opens for SCRIPT, and none for SQL', async () => {
    const script = pageWith('SCRIPT', {})
    script.openDebugSession()
    await flush()
    expect(script.debugSessionId).toBe('s-1')
    const sql = pageWith('SQL', {})
    await sql.openDebugSession()
    expect(sql.debugSessionId).toBeNull()
    expect(callsTo(sql, /debug\/session$/).length).toBe(0)
  })

  it('sends the session id with the run, polls while it runs, and stops on the terminal state', async () => {
    let reads = 0
    const page = pageWith('SCRIPT', {
      events: request => {
        reads += 1
        const seq = request.params.seq
        if (reads === 1) {
          return { data: { code: 0, data: { state: 'RUNNING', seq: 2, truncated: false, events: [
            { seq: 1, kind: 'start', at: 1 }, { seq: 2, kind: 'step', line: 1, at: 2 }] } } }
        }
        return { data: { code: 0, data: { state: 'DONE', seq: 4, truncated: true, events: [
          { seq: 3, kind: 'step', line: 2, at: 3 }, { seq: 4, kind: 'done', at: 4, stopped: false, elapsedMs: 2 }] } } }
      }
    })
    await page.openDebugSession()
    page.showDebugDrawer = true
    page.handleExecuteDebug()
    await flush()
    await flush()
    // the run answered at once: the final read found RUNNING (the fake's first page) and the poll carries on
    // for the next tick half a second later, which is the page that says DONE
    await new Promise(resolve => setTimeout(resolve, 700))
    const run = callsTo(page, /assignment\/debug$/)[0]
    expect(JSON.parse(run.data).debugSessionId).toBe('s-1')
    expect(page.traceState).toBe('DONE')
    expect(page.traceEvents.map(e => e.seq)).toEqual([1, 2, 3, 4])
    expect(page.traceTruncated).toBe(true)
    // the run's answer came, the final read found DONE: no more polling
    const readsAfterDone = callsTo(page, /\/events$/).length
    await new Promise(resolve => setTimeout(resolve, 700))
    expect(callsTo(page, /\/events$/).length).toBe(readsAfterDone)
    // the trace rows: two steps on two lines
    const rows = common.computed.traceRows.call(page)
    expect(rows.map(r => [r.line, r.count])).toEqual([[1, 1], [2, 1]])
    // the last step was marked in the editor, and stayed there when the run ended
    expect(page.$refs.scriptEditer.highlightLine).toHaveBeenLastCalledWith(2)
    expect(page.traceActiveLine).toBe(2)
  })

  it('stops a running session when the drawer closes and keeps a finished one', async () => {
    const page = pageWith('SCRIPT', {})
    await page.openDebugSession()
    page.traceState = 'RUNNING'
    page.handleDebugDrawerClose()
    expect(callsTo(page, /\/stop$/).length).toBe(1)
    expect(page.debugSessionId).toBeNull()
    expect(page.$refs.scriptEditer.highlightLine).toHaveBeenCalledWith(0)

    const finished = pageWith('SCRIPT', {})
    await finished.openDebugSession()
    finished.traceState = 'DONE'
    finished.handleDebugDrawerClose()
    expect(callsTo(finished, /\/stop$/).length).toBe(0)
  })

  it('a click on a trace row marks its line, and the log view filters by kind', async () => {
    const page = pageWith('SCRIPT', {})
    page.traceEvents = [
      { seq: 1, kind: 'step', line: 3, at: 1 },
      { seq: 2, kind: 'sql', text: 'select 1', params: [1, 'a'], costs: 7, at: 2 },
      { seq: 3, kind: 'print', text: 'hi', at: 3 }
    ]
    page.traceView = 'log'
    page.logFilter = 'sql'
    expect(common.computed.traceLog.call(page).map(e => e.kind)).toEqual(['sql'])
    expect(common.computed.traceRows.call(page)[0].did.map(d => d.kind)).toEqual(['sql', 'print'])
    expect(common.computed.paramsText.call(page)([1, 'a'])).toBe('1, a')
    page.handleTraceRowClick(common.computed.traceRows.call(page)[0])
    expect(page.$refs.scriptEditer.highlightLine).toHaveBeenCalledWith(3)
    expect(page.traceActiveLine).toBe(3)
    expect(common.computed.traceStateText.call(page)).toBe('')
    page.traceState = 'STOPPED'
    expect(common.computed.traceStateText.call(page)).toBe('common2.traceState_STOPPED')
  })
})
