// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSession from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'
import * as permissions from '../src/utils/permissions'

const sourceOf = file => readFileSync(new NodeURL('../src/views/' + file, import.meta.url), 'utf8')
const listSource = sourceOf('function/list.vue')
const commonSource = sourceOf('function/common.vue')
const routerSource = readFileSync(new NodeURL('../src/router/index.js', import.meta.url), 'utf8')
const menuSource = readFileSync(new NodeURL('../src/utils/menuVisibility.js', import.meta.url), 'utf8')
const manageSource = sourceOf('user/manage.vue')

const list = loadViewOptions('../../src/views/function/list.vue')
const common = loadViewOptions('../../src/views/function/common.vue', {
  '../../utils/debugSession.js': debugSession,
  '../../utils/debugStorage.js': debugStorage
})

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

function pageWith (options, can) {
  permissions.__installForTest(can || { SCRIPT_FUNCTION: ['R', 'C', 'U', 'D'] }, 'USER')
  const $t = (key, args) => key + (args ? ':' + JSON.stringify(args) : '')
  const page = Object.assign({}, options.data.call({ $t }), options.methods, {
    $t,
    $route: { query: {} },
    $router: { push: vi.fn() },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0, data: [] } })),
    $message: vi.fn(),
    $alert: vi.fn(),
    $confirm: vi.fn(() => Promise.resolve()),
    $refs: { form: { validate: cb => cb(true) } },
    $can: (module, action) => permissions.can(module, action)
  })
  return page
}

describe('the script function pages (D4)', () => {
  beforeEach(() => permissions.__installForTest(null))

  it('the route sits under the interface folder, in the menu through SCRIPT_FUNCTION R, and in the matrix editor', () => {
    expect(routerSource).toContain("path: '/interface/function'")
    expect(routerSource).toContain("path: '/interface/function/detail'")
    expect(menuSource).toContain('"/interface/function": "SCRIPT_FUNCTION"')
    expect(manageSource).toContain('"SCRIPT_FUNCTION"')
  })

  it('offers create, edit and delete behind their own cells and nothing else', () => {
    expect(listSource).toContain('v-if="$can(\'SCRIPT_FUNCTION\',\'C\')"')
    expect(listSource).toContain('v-if="$can(\'SCRIPT_FUNCTION\',\'U\')"')
    expect(listSource).toContain('v-if="$can(\'SCRIPT_FUNCTION\',\'D\')"')
    expect(listSource).toContain('v-if="$can(\'SCRIPT_FUNCTION\',\'R\')"')
    expect(listSource).toContain('@click="handleAdd"')
    expect(listSource).toContain('@click="handleUpdate(scope.$index, scope.row)"')
    expect(listSource).toContain('@click="handleDelete(scope.$index, scope.row)"')
    expect(listSource).not.toContain('$isAdmin()')
    // a USER's default is R alone: the detail button, none of the others
    const page = pageWith(list, { SCRIPT_FUNCTION: ['R'] })
    expect(page.$can('SCRIPT_FUNCTION', 'R')).toBe(true)
    expect(page.$can('SCRIPT_FUNCTION', 'C')).toBe(false)
  })

  it('asks before a delete, naming the number of callers the server reports', async () => {
    const page = pageWith(list)
    const row = { id: 7, name: 'double' }
    page.$http = vi.fn(request => Promise.resolve(
      /usages$/.test(request.url)
        ? { data: { code: 0, data: [{ apiId: 1 }, { apiId: 2 }] } }
        : { data: { code: 0, data: [], pagination: { page: 1, size: 10, total: 0 } } }))
    page.handleDelete(0, row)
    await flush()
    expect(page.$confirm).toHaveBeenCalledTimes(1)
    const text = page.$confirm.mock.calls[0][0]
    expect(text).toContain('fn.deleteConfirm:')
    expect(text).toContain('"n":2')
    expect(page.$confirm.mock.calls[0][1]).toBe('fn.deleteConfirmTitle')
    // a failed count: the question without a number
    page.$http = vi.fn(() => Promise.resolve({ data: { code: 1, message: 'nope' } }))
    page.handleDelete(0, row)
    await flush()
    expect(page.$confirm.mock.calls[1][0]).toContain('fn.deleteConfirmNone')
  })

  it('the editor locks the name once the function exists, and saves what the editor holds', async () => {
    expect(commonSource).toContain(':disabled="readonly || !!form.id"')
    expect(commonSource).toContain("v-if=\"$can('SCRIPT_FUNCTION','C') && !form.id\"")
    expect(commonSource).toContain("v-if=\"$can('SCRIPT_FUNCTION','U') && form.id\"")
    const page = pageWith(common)
    page.$refs.scriptEditer = { queryContent: () => ['return n * 2'], validateNow: vi.fn() }
    page.form = { id: null, name: 'double', description: 'd', returnType: 'Integer', enabled: true, script: 'return n * 2',
      parameters: [{ name: 'n', type: 'LONG', required: true, defaultValue: '', remark: '' }] }
    page.$http = vi.fn(() => Promise.resolve({ data: { code: 0, data: 10 } }))
    page.handleSave(false)
    await flush()
    const request = page.$http.mock.calls[0][0]
    expect(request.url).toBe('/datapoly/manager/api/v1/script-function/create')
    const body = JSON.parse(request.data)
    expect(body.name).toBe('double')
    expect(body.script).toBe('return n * 2')
    expect(body.parameters[0].name).toBe('n')
    expect(body.id).toBeNull()
    expect(page.form.id).toBe(10)
    // an update carries the id
    page.handleSave(true)
    await flush()
    // the save, then the usages reload of the saved function
    const writes = page.$http.mock.calls.map(call => call[0]).filter(request => /script-function\/(create|update)$/.test(request.url))
    expect(writes.map(request => request.url.split('/').pop())).toEqual(['create', 'update'])
    expect(JSON.parse(writes[1].data).id).toBe(10)
    // a parameter without a name is refused before anything is sent
    const before = page.$http.mock.calls.length
    page.form.parameters.push({ name: '  ', type: 'STRING', required: false, defaultValue: '', remark: '' })
    page.handleSave(true)
    await flush()
    expect(page.$http.mock.calls.length).toBe(before)
    expect(page.$alert).toHaveBeenCalled()
  })

  it('debugs the body as an API script: the declared parameters as the inputs, a datasource for db', async () => {
    const page = pageWith(common)
    page.$refs.scriptEditer = { queryContent: () => ['return n * 2'], validateNow: vi.fn() }
    page.form = { id: 10, name: 'double', parameters: [{ name: 'n', type: 'LONG', required: true, defaultValue: '', remark: '' }], script: 'return n * 2' }
    page.debugDataSourceId = 4
    page.$http = vi.fn(() => Promise.resolve({ data: { code: 0, data: { answer: 6, logs: '', types: [] } } }))
    page.handleDebug()
    expect(page.showDebugDrawer).toBe(true)
    expect(page.debugParams).toEqual([expect.objectContaining({ name: 'n', type: 'LONG', required: true, value: null })])
    page.debugParams[0].value = '3'
    page.handleExecuteDebug()
    await flush()
    const request = page.$http.mock.calls[0][0]
    expect(request.url).toBe('/datapoly/manager/api/v1/assignment/debug')
    const body = JSON.parse(request.data)
    expect(body.engine).toBe('SCRIPT')
    expect(body.dataSourceId).toBe(4)
    expect(body.contextList).toEqual(['return n * 2'])
    expect(body.paramValues[0].value).toBe('3')
    expect(page.debugResponse).toBe(6)
    // the values survive a reopened drawer
    page.handleDebug()
    expect(page.debugParams[0].value).toBe('3')
    // no datasource: refused before the drawer
    page.debugDataSourceId = null
    page.showDebugDrawer = false
    page.handleDebug()
    expect(page.showDebugDrawer).toBe(false)
    expect(page.$alert).toHaveBeenCalled()
  })
})
