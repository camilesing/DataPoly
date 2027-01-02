// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSession from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'
import { forgetDebug, history, lastParams, addHistory } from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSession,
  '../../utils/debugStorage.js': debugStorage
})

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

function pageWith (runAnswer) {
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
    createParam: {
      id: 77, engine: 'SQL', dataSourceId: 4, method: 'POST', path: '/order/detail', contentType: 'application/json',
      namingStrategy: 'CAMEL_CASE', formatMap: [], dollarAllowed: false
    },
    gatewayApiPrefix: '/gw',
    $refs: { sqlEditors: { queryContent: () => ['select 1'] } }
  })
  page.$http = vi.fn(request => /assignment\/debug$/.test(request.url)
    ? Promise.resolve(runAnswer)
    : Promise.resolve({ data: { code: 0, data: { sessionId: 's-1' } } }))
  return page
}

const debugRequests = page => page.$http.mock.calls.map(c => c[0]).filter(r => /assignment\/debug$/.test(r.url))

describe('the debug drawer: what it remembers (C3)', () => {
  beforeEach(() => forgetDebug())

  it('offers the history dropdown and the cURL button in the drawer', () => {
    expect(source).toMatch(/class="debug-history-bar"/)
    expect(source).toMatch(/v-model="debugHistoryChoice"[\s\S]*?@change="handleDebugHistoryPick"/)
    expect(source).toMatch(/@click="handleCopyCurl"/)
  })

  it('fills the rows with the last run\'s values when the drawer opens, and remembers each run', async () => {
    addHistory(77, { at: 1, elapsedMs: 5, ok: true, params: [] })
    debugStorage.saveParams(77, [{ name: 'id', isArray: false, value: 9 }])
    const page = pageWith({ data: { code: 0, data: { answer: 1, logs: '', types: [] } } })
    page.inputParams = [{ id: 'a', name: 'id', type: 'LONG', isArray: false, required: true, defaultValue: '', remark: '', children: [] }]
    page.createParam.dataSourceId = 4
    page.handleDebug()
    expect(page.debugParams[0].value).toBe(9)
    expect(page.debugHistory.length).toBe(1)

    page.handleExecuteDebug()
    await flush()
    await flush()
    expect(debugRequests(page).length).toBe(1)
    expect(lastParams(77)).toEqual({ id: 9 })
    expect(history(77).length).toBe(2)
    expect(history(77)[0].ok).toBe(true)
    expect(history(77)[0].elapsedMs).toBeGreaterThanOrEqual(0)
    expect(history(77)[0].params[0].name).toBe('id')
  })

  it('records a failed run with its line, and a picked entry refills the rows', async () => {
    const page = pageWith({ data: { code: 1, message: 'boom', data: { errorLine: 4, logs: 'x' } } })
    page.debugParams = [{ id: 'a', name: 'id', type: 'LONG', isArray: false, value: 1, children: [] }]
    page.showDebugDrawer = true
    page.handleExecuteDebug()
    await flush()
    await flush()
    const entry = history(77)[0]
    expect(entry.ok).toBe(false)
    expect(entry.errorLine).toBe(4)
    expect(page.debugHistory.length).toBe(1)
    expect(page.historyLabel(entry)).toContain('common2.debugHistoryFailed:')
    expect(page.historyLabel(entry)).toContain('"line":4')
    // pick it: the rows take the entry's parameters back
    page.debugParams[0].value = 999
    page.handleDebugHistoryPick(0)
    expect(page.debugParams[0].value).toBe(1)
    expect(page.debugParams[0].id).toBe('a')
  })

  it('copies the run as a cURL with the gateway prefix and the token placeholder', () => {
    const page = pageWith({})
    page.debugParams = [{ name: 'id', isArray: false, value: 7 }]
    const writeText = vi.fn(() => Promise.resolve())
    const original = globalThis.navigator
    Object.defineProperty(globalThis, 'navigator', { value: { clipboard: { writeText } }, configurable: true })
    try {
      page.handleCopyCurl()
    } finally {
      Object.defineProperty(globalThis, 'navigator', { value: original, configurable: true })
    }
    expect(writeText).toHaveBeenCalledTimes(1)
    const curl = writeText.mock.calls[0][0]
    expect(curl).toContain("curl -X POST '/gw/order/detail'")
    expect(curl).toContain("  -H 'Authorization: <APP_TOKEN>'")
    expect(curl).toContain('{"id":7}')
  })
})
