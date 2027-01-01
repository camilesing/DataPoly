// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue')

function pageWith (scriptTimeoutSeconds, engine) {
  return Object.assign({}, common.methods, {
    $t: key => key,
    $alert: vi.fn(),
    $message: vi.fn(),
    $router: { push: vi.fn() },
    $route: { query: {} },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0 } })),
    $refs: {
      form: { validate: cb => cb(true) },
      sqlEditors: { queryContent: () => ['return 1'] }
    },
    createParam: {
      id: 1,
      group: 2,
      module: 3,
      dataSourceId: 4,
      name: 'demo',
      method: 'POST',
      contentType: 'application/json',
      path: 'demo',
      open: false,
      alarm: false,
      dollarAllowed: false,
      scriptTimeoutSeconds: scriptTimeoutSeconds,
      flowStatus: false,
      flowGrade: 1,
      flowCount: 5,
      cacheKeyType: 'NONE',
      cacheKeyExpr: '',
      cacheExpireSeconds: 300,
      engine: engine,
      namingStrategy: 'CAMEL_CASE',
      formatMap: []
    },
    inputParams: [],
    outputParams: [],
    handleCreateSave: vi.fn(),
    handleUpdateSave: vi.fn()
  })
}

describe('interface script timeout', () => {
  it('is offered in the Interface Config tab for the SCRIPT engine only, empty by default', () => {
    expect(source).toMatch(/<el-row v-if="createParam\.engine==='SCRIPT'">[\s\S]*?<el-input-number v-model="createParam\.scriptTimeoutSeconds"/)
    expect(source).toMatch(/v-model="createParam\.scriptTimeoutSeconds"[\s\S]*?:max="86400"/)
    const data = common.data.call({ $t: key => key })
    expect(data.createParam.scriptTimeoutSeconds).toBeNull()
  })

  it('loads the detail value and falls back to empty, which means the global timeout', () => {
    const page = pageWith(null, 'SCRIPT')
    page.mergeFormatMap = () => []

    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'SCRIPT', sqlList: [], scriptTimeoutSeconds: 30 })
    expect(page.createParam.scriptTimeoutSeconds).toBe(30)

    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'SQL', sqlList: [] })
    expect(page.createParam.scriptTimeoutSeconds).toBeNull()
  })

  it('submits the timeout with the create and update bodies', () => {
    const page = pageWith(30, 'SCRIPT')

    common.methods.handleCreateSave.call(page, ['return 1'])
    const body = JSON.parse(page.$http.mock.calls[0][0].data)
    expect(body.scriptTimeoutSeconds).toBe(30)

    const cleared = pageWith(null, 'SCRIPT')
    common.methods.handleCreateSave.call(cleared, ['return 1'])
    expect(JSON.parse(cleared.$http.mock.calls[0][0].data).scriptTimeoutSeconds).toBeNull()
  })
})
