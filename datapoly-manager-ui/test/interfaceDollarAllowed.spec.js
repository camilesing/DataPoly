// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue')

function pageWithSql (sqls, dollarAllowed) {
  return Object.assign({}, common.methods, {
    $t: key => key,
    $alert: vi.fn(),
    $message: vi.fn(),
    $router: { push: vi.fn() },
    $route: { query: {} },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0 } })),
    $refs: {
      form: { validate: cb => cb(true) },
      sqlEditors: { queryContent: () => sqls }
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
      dollarAllowed: dollarAllowed,
      flowStatus: false,
      flowGrade: 1,
      flowCount: 5,
      cacheKeyType: 'NONE',
      cacheKeyExpr: '',
      cacheExpireSeconds: 300,
      engine: 'SQL',
      namingStrategy: 'CAMEL_CASE',
      formatMap: []
    },
    inputParams: [],
    outputParams: [],
    handleCreateSave: vi.fn(),
    handleUpdateSave: vi.fn()
  })
}

describe('interface dollar substitution switch', () => {
  it('is shown in the Interface Config tab and defaults off', () => {
    expect(source).toMatch(/<el-switch v-model="createParam\.dollarAllowed"/)
    expect(source).toMatch(/v-model="createParam\.dollarAllowed"[\s\S]*?:disabled="isOnlyShowDetail"/)
    const data = common.data.call({ $t: key => key })
    expect(data.createParam.dollarAllowed).toBe(false)
  })

  it('loads existing interfaces as off unless the detail explicitly says true', () => {
    const page = pageWithSql([], false)
    page.mergeFormatMap = () => []

    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'SQL', sqlList: [] })
    expect(page.createParam.dollarAllowed).toBe(false)

    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'SQL', sqlList: [], dollarAllowed: true })
    expect(page.createParam.dollarAllowed).toBe(true)
  })

  it('blocks saving SQL containing ${} while the switch is off', () => {
    const page = pageWithSql(["select * from t where name = '${name}'"], false)

    common.methods.validateAndSubmit.call(page, false)

    expect(page.$alert).toHaveBeenCalled()
    expect(page.$alert.mock.calls[0][0]).toBe('common2.dollarNotAllowedTip')
    expect(page.handleCreateSave).not.toHaveBeenCalled()
    expect(page.handleUpdateSave).not.toHaveBeenCalled()
  })

  it('lets the same SQL through once the switch is on and submits the flag', () => {
    const page = pageWithSql(["select * from t where name = '${name}'"], true)

    common.methods.validateAndSubmit.call(page, false)

    expect(page.$alert).not.toHaveBeenCalled()
    expect(page.handleCreateSave).toHaveBeenCalledWith(["select * from t where name = '${name}'"])

    common.methods.handleCreateSave.call(page, ['select 1'])
    const body = JSON.parse(page.$http.mock.calls[0][0].data)
    expect(body.dollarAllowed).toBe(true)
  })
})
