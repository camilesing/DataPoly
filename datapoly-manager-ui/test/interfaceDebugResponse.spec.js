// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSessionUtils from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSessionUtils,
  '../../utils/debugStorage.js': debugStorage
})

/** The page as handleDebug / handleExecuteDebug see it: a SCRIPT API with the drawer's state. */
function page () {
  return Object.assign({}, common.data.call({ $t: key => key }), common.methods, {
    $t: key => key,
    $alert: vi.fn(),
    $message: vi.fn(),
    $router: { push: vi.fn() },
    $route: { query: {} },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0 } })),
    $refs: {
      form: { validate: cb => cb(true) },
      sqlEditors: { queryContent: () => ['select 1'] },
      scriptEditer: { queryContent: () => ["resp.exit(4001, 'insufficient balance'); return 'after'"] },
      graphqlEditer: { queryContent: () => ['{ a }'] }
    },
    inputParams: [],
    outputParams: []
  })
}

describe('the debug drawer response tab', () => {
  it('is rendered only when the run made a response decision, next to the result and the log', () => {
    expect(source).toMatch(/<el-tab-pane :label="\$t\('common2\.executeInfo'\)">[\s\S]*?<el-tab-pane v-if="debugHttpResponse"\s+:label="\$t\('common2\.executeResponse'\)">/)
    // the summary fields the tab shows
    for (const field of ['kind', 'status', 'headers', 'code', 'message', 'location', 'contentType', 'body', 'truncated', 'filename', 'size']) {
      expect(source).toContain('debugHttpResponse.' + field)
    }
    expect(common.data.call({ $t: key => key }).debugHttpResponse).toBeNull()
  })

  it('opening the drawer clears the previous decision', () => {
    const p = page()
    p.createParam = Object.assign({}, p.createParam, { engine: 'SCRIPT', dataSourceId: 4 })
    p.debugHttpResponse = { kind: 'exit', status: 200 }
    p.handleDebug()
    expect(p.debugHttpResponse).toBeNull()
  })

  it('takes the decision from the debug answer, and nothing when the run made none', async () => {
    const p = page()
    p.createParam = Object.assign({}, p.createParam, { engine: 'SCRIPT', dataSourceId: 4 })
    p.$http = vi.fn(() => Promise.resolve({
      data: {
        code: 0,
        data: {
          answer: { code: 4001, message: 'insufficient balance', data: null },
          logs: '',
          types: [],
          response: { kind: 'exit', status: 200, headers: {}, code: 4001, message: 'insufficient balance' }
        }
      }
    }))
    p.debugParams = []
    p.handleExecuteDebug()
    await Promise.resolve()
    await Promise.resolve()
    expect(p.debugHttpResponse).toEqual({
      kind: 'exit', status: 200, headers: {}, code: 4001, message: 'insufficient balance'
    })
    expect(p.debugResponse.code).toBe(4001)

    // a run that touched no resp: SQL engine, or a script without resp — no tab
    const q = page()
    q.createParam = Object.assign({}, q.createParam, { engine: 'SQL', dataSourceId: 4 })
    q.$http = vi.fn(() => Promise.resolve({
      data: { code: 0, data: { answer: [], logs: '', types: [] } }
    }))
    q.debugParams = []
    q.handleExecuteDebug()
    await Promise.resolve()
    await Promise.resolve()
    expect(q.debugHttpResponse).toBeNull()
  })

  it('marks the failed line in the script editor after a failed SCRIPT debug run', async () => {
    const p = page()
    p.createParam = Object.assign({}, p.createParam, { engine: 'SCRIPT', dataSourceId: 4 })
    const marks = []
    p.$refs.scriptEditer.markRuntimeError = (line, message) => marks.push([line, message])
    p.$http = vi.fn(() => Promise.resolve({
      data: { code: 1, message: 'IllegalStateException: boom', data: { errorLine: 5, logs: 'the records' } }
    }))
    p.debugParams = []
    p.handleExecuteDebug()
    await Promise.resolve()
    await Promise.resolve()
    expect(marks).toEqual([[5, 'IllegalStateException: boom']])
    expect(p.debugConsoleLog).toBe('the records')

    // a failure without a script line (errorLine 0) marks nothing; the SQL engine never asks
    const q = page()
    q.createParam = Object.assign({}, q.createParam, { engine: 'SCRIPT', dataSourceId: 4 })
    const none = []
    q.$refs.scriptEditer.markRuntimeError = (line, message) => none.push([line, message])
    q.$http = vi.fn(() => Promise.resolve({
      data: { code: 1, message: 'x', data: { errorLine: 0, logs: '' } }
    }))
    q.debugParams = []
    q.handleExecuteDebug()
    await Promise.resolve()
    await Promise.resolve()
    expect(none).toEqual([])
  })
})

