// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSessionUtils from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSessionUtils,
  '../../utils/debugStorage.js': debugStorage
})

/** The page as handleDebug sees it, with declared parameters carrying validations. */
function page () {
  const data = common.data.call({ $t: key => key })
  return Object.assign({}, data, common.methods, {
    $t: key => key,
    $message: vi.fn(), $alert: vi.fn(), $router: { push: vi.fn() }, $route: { query: {} },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0, data: { answer: null, logs: '', types: [] } } })),
    $refs: { sqlEditors: { queryContent: () => ['select 1'] } },
    createParam: Object.assign({}, data.createParam, { engine: 'SQL', dataSourceId: 4 }),
    inputParams: [
      { id: 'a', name: 'name', type: 'STRING', isArray: false, required: true, location: 'REQUEST_FORM',
        validationRegex: '[a-z]+', children: [] },
      { id: 'b', name: 'amount', type: 'LONG', isArray: false, required: true, location: 'REQUEST_FORM',
        validationExpr: '#value > 0 && #value < 100', children: [] },
      { id: 'c', name: 'tags', type: 'STRING', isArray: true, required: false, location: 'REQUEST_FORM', children: [] }
    ],
    outputParams: [],
    debugParams: [], debugHistory: [],
    openDebugSession: () => Promise.resolve()
  })
}

describe('interface parameter validation (round 3, B)', () => {
  it('offers the two declaration columns in the parameter table, the expression disabled for arrays', () => {
    expect(source).toMatch(/v-model="scope\.row\.validationRegex"/)
    expect(source).toMatch(/v-model="scope\.row\.validationExpr"/)
    expect(source).toMatch(/:disabled="isOnlyShowDetail \|\| scope\.row\.isArray"/)
  })

  it('carries the declared validations into the debug rows, so the debug run judges what the gateway judges', () => {
    const page_ = page()
    page_.handleDebug()
    const byName = Object.fromEntries(page_.debugParams.map(row => [row.name, row]))
    expect(byName.name.validationRegex).toBe('[a-z]+')
    expect(byName.amount.validationExpr).toBe('#value > 0 && #value < 100')
    expect(byName.tags.validationRegex).toBeNull()
    expect(byName.tags.validationExpr).toBeNull()
    page_.handleExecuteDebug()
    const call = page_.$http.mock.calls.find(c => String(c[0].url).endsWith('/assignment/debug'))
    const sent = JSON.parse(call[0].data).paramValues
    expect(sent.find(row => row.name === 'name').validationRegex).toBe('[a-z]+')
    expect(sent.find(row => row.name === 'amount').validationExpr).toBe('#value > 0 && #value < 100')
  })
})
