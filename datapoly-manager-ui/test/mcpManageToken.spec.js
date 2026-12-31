// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import qs from 'qs'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/mcp/client.vue', { qs })
const source = readFileSync(new NodeURL('../src/views/mcp/client.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))
const ADMIN = () => true
const USER = () => false
const formOf = name => ({ [name]: { validate: done => done(true) } })
const sentForm = request => new URLSearchParams(request.mock.calls[0][0].data)

/** The MCP token page around one of its two boxes; every request answers `answer`. */
function pageOf (isAdmin, refs, answer) {
  return Object.assign(view.data.call({ $t: key => key }), view.methods, {
    $t: key => key,
    $isAdmin: isAdmin,
    $refs: refs,
    $message: vi.fn(),
    loadData: vi.fn(),
    $http: httpOf(vi.fn(() => Promise.resolve(answer || { data: { code: 0 } })))
  })
}

// The form-encoded body of a create/update, as the backend reads it
const paramOf = (request, name) => sentForm(request).get(name)
const hasParam = (request, name) => sentForm(request).has(name)

describe('MCP tokens: a manage token is recognisable in the list', () => {
  // Regression: a manage token could be created through the API only, and nothing on the page
  // told it from a data token
  it('a type column shows a manage token as a prominent tag, a data token as a quiet one', () => {
    const at = source.indexOf(":label=\"$t('mcp.tokenType')\"")
    expect(at).toBeGreaterThan(-1)
    const column = source.slice(at, source.indexOf('</el-table-column>', at))
    expect(column).toMatch(/<el-tag v-if="scope\.row\.manage"\s+type="danger"\s+effect="dark"[\s\S]*\{\{ \$t\('mcp\.manageToken'\) \}\}/)
    expect(column).toMatch(/<el-tag v-else\s+type="info"[\s\S]*\{\{ \$t\('mcp\.dataToken'\) \}\}/)
  })

  it('the words exist in both languages', () => {
    expect(zh.mcp.manageToken).toBe('管理令牌')
    expect(en.mcp.manageToken).toBe('Manage token')
    expect(zh.mcp.dataToken).toBe('数据令牌')
    expect(en.mcp.dataToken).toBe('Data token')
    expect(zh.mcp.tokenType).toBe('类型')
    expect(en.mcp.tokenType).toBe('Type')
  })
})

describe('MCP tokens: the manage switch of the create box', () => {
  // Regression: granting manage=true is ADMIN-only on the backend (a USER drawing the switch
  // would only draw a 403)
  it('is offered to an ADMIN only, in both boxes, together with the warning', () => {
    const switches = source.match(/<el-form-item v-if="\$isAdmin\(\)"\s+:label="\$t\('mcp\.manageToken'\)"/g)
    expect(switches).toHaveLength(2)
    expect(source.match(/\$t\('mcp\.manageTokenTip'\)/g)).toHaveLength(2)
    expect(zh.mcp.manageTokenTip).toContain('管理员')
    expect(en.mcp.manageTokenTip).toContain('admin-equivalent')
  })

  it('a new box always starts with the switch off', () => {
    const page = pageOf(ADMIN)
    page.createform = { name: 'ops', manage: true }

    view.methods.addGroup.call(page)

    expect(page.createFormVisible).toBe(true)
    expect(page.createform.manage).toBe(false)
  })

  it('an ADMIN with the switch on creates a manage token', async () => {
    const page = pageOf(ADMIN, formOf('createform'))
    page.createform = { name: 'ops', manage: true }

    view.methods.handleCreate.call(page)
    await flush()

    expect(paramOf(page.$http, 'name')).toBe('ops')
    expect(paramOf(page.$http, 'manage')).toBe('true')
  })

  it('an ADMIN with the switch off creates a data token', async () => {
    const page = pageOf(ADMIN, formOf('createform'))
    page.createform = { name: 'etl', manage: false }

    view.methods.handleCreate.call(page)
    await flush()

    expect(paramOf(page.$http, 'manage')).toBe('false')
  })

  it('a USER is not offered the switch, and the request carries no manage flag at all', async () => {
    const page = pageOf(USER, formOf('createform'))
    page.createform = { name: 'etl', manage: true }

    view.methods.handleCreate.call(page)
    await flush()

    expect(paramOf(page.$http, 'name')).toBe('etl')
    expect(hasParam(page.$http, 'manage')).toBe(false)
  })
})

describe('MCP tokens: the manage switch of the edit box', () => {
  // The backend keeps the type of a token whose update names no manage flag, so the flag is sent
  // only once the switch changed something
  it('an ADMIN who leaves the switch alone sends no manage flag', async () => {
    const page = pageOf(ADMIN, formOf('updateform'))
    view.methods.handleUpdate.call(page, 0, { id: 5, name: 'ops', manage: true })
    expect(page.updateform.manage).toBe(true)
    page.updateform.name = 'ops2'

    view.methods.handleSave.call(page)
    await flush()

    expect(paramOf(page.$http, 'name')).toBe('ops2')
    expect(hasParam(page.$http, 'manage')).toBe(false)
  })

  it('an ADMIN who turns a data token into a manage token sends manage=true', async () => {
    const page = pageOf(ADMIN, formOf('updateform'))
    view.methods.handleUpdate.call(page, 0, { id: 5, name: 'etl', manage: false })
    page.updateform.manage = true

    view.methods.handleSave.call(page)
    await flush()

    expect(paramOf(page.$http, 'manage')).toBe('true')
  })

  it('an ADMIN who turns a manage token into a data token sends manage=false', async () => {
    const page = pageOf(ADMIN, formOf('updateform'))
    view.methods.handleUpdate.call(page, 0, { id: 5, name: 'ops', manage: true })
    page.updateform.manage = false

    view.methods.handleSave.call(page)
    await flush()

    expect(paramOf(page.$http, 'manage')).toBe('false')
  })

  it('a USER editing a manage token changes its name only: the type stays what it is', async () => {
    const page = pageOf(USER, formOf('updateform'))
    view.methods.handleUpdate.call(page, 0, { id: 5, name: 'ops', manage: true })
    page.updateform.manage = false

    view.methods.handleSave.call(page)
    await flush()

    expect(paramOf(page.$http, 'name')).toBe('ops')
    expect(hasParam(page.$http, 'manage')).toBe(false)
  })
})

describe('MCP tokens: the addresses in the token box', () => {
  const TOKEN = { data: { code: 0, data: 'tok-5' } }
  const endpoints = {
    data: {
      code: 0,
      data: {
        sseAddrPrefix: '/mcp/sse?token=',
        streamAddrPrefix: '/mcp?token=',
        adminSseAddrPrefix: '/mcp/admin/sse?token=',
        adminStreamAddrPrefix: '/mcp/admin?token='
      }
    }
  }
  const tokenPage = () => Object.assign(view.data.call({ $t: key => key }), view.methods, {
    $t: key => key,
    $http: httpOf(vi.fn())
  })

  // Regression: a manage token reaches the admin MCP server, but the box showed it the data
  // endpoints, which refuse it
  it('a manage token is shown the admin endpoints', async () => {
    const page = tokenPage()
    page.$http.mockReturnValueOnce(Promise.resolve(TOKEN)).mockReturnValueOnce(Promise.resolve(endpoints))

    view.methods.handleShowToken.call(page, 0, { id: 5, manage: true })
    await flush()

    expect(page.tokenIsManage).toBe(true)
    expect(page.clientTokenValue).toBe('tok-5')
    expect(page.serverSseUrlAddress).toBe('/mcp/admin/sse?token=tok-5')
    expect(page.serverStreamUrlAddress).toBe('/mcp/admin?token=tok-5')
  })

  it('a data token keeps the data endpoints', async () => {
    const page = tokenPage()
    page.$http.mockReturnValueOnce(Promise.resolve(TOKEN)).mockReturnValueOnce(Promise.resolve(endpoints))

    view.methods.handleShowToken.call(page, 0, { id: 6 })
    await flush()

    expect(page.tokenIsManage).toBe(false)
    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-5')
    expect(page.serverStreamUrlAddress).toBe('/mcp?token=tok-5')
  })

  it('an answer without admin endpoints falls back to the data ones rather than to "undefined"', async () => {
    const page = tokenPage()
    const older = { data: { code: 0, data: { sseAddrPrefix: '/mcp/sse?token=', streamAddrPrefix: '/mcp?token=' } } }
    page.$http.mockReturnValueOnce(Promise.resolve(TOKEN)).mockReturnValueOnce(Promise.resolve(older))

    view.methods.handleShowToken.call(page, 0, { id: 5, manage: true })
    await flush()

    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-5')
    expect(page.serverStreamUrlAddress).toBe('/mcp?token=tok-5')
  })

  it('closing the box forgets the type with the token, and the box says which server it reaches', () => {
    const page = tokenPage()
    page.tokenIsManage = true

    view.methods.clearToken.call(page)

    expect(page.tokenIsManage).toBe(false)
    expect(source).toMatch(/<el-alert v-if="tokenIsManage"\s+:title="\$t\('mcp\.manageTokenAddressTip'\)"/)
    expect(zh.mcp.manageTokenAddressTip).toContain('管理令牌')
    expect(en.mcp.manageTokenAddressTip).toContain('manage token')
  })

  // The plaintext endpoint is ADMIN-only on the backend, for a manage token like for any other
  it('reading the plaintext stays behind isAdmin(), as the backend keeps it', () => {
    const at = source.indexOf('@click="handleShowToken(scope.$index, scope.row)"')
    const tag = source.slice(source.lastIndexOf('<el-button', at), source.indexOf('>', at) + 1)
    expect(tag).toMatch(/v-if="\$isAdmin\(\)"/)
  })
})
