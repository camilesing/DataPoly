// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/user/manage.vue')
const methods = view.methods
const source = readFileSync(new NodeURL('../src/views/user/manage.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))
const NO_ACTIONS = { R: false, C: false, U: false, D: false, X: false }

/** The admin user page with the permission box of nobody open. */
function pageOf () {
  return Object.assign(view.data(), methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: httpOf(vi.fn(() => Promise.resolve({ data: { code: 0 } })))
  })
}

const opened = async (data, role) => {
  const page = pageOf()
  page.$http.get.mockReturnValueOnce(Promise.resolve({ data: { code: 0, data: data } }))
  methods.handlePermissions.call(page, { username: 'bob', role: role || 'USER' })
  await flush()
  return page
}
const rowOf = (page, module) => page.permissionRows.find(row => row.module === module)
const savedItems = page => {
  methods.handleSavePermissions.call(page)
  return JSON.parse(page.$http.mock.calls[page.$http.mock.calls.length - 1][0].data).items
}

describe('user permissions: the box shows the effective matrix', () => {
  // Regression: the box listed the configured rows, so a fresh USER (no row at all) looked like
  // "nothing anywhere", while every module is in fact read-only for them
  it('a fresh USER is shown read-only on every module, each marked as the default', async () => {
    const page = await opened([])

    expect(page.permissionRows.map(row => row.module)).toEqual(page.modules)
    page.permissionRows.forEach(row => {
      expect(row.customized).toBe(false)
      expect(row.actions).toEqual({ ...NO_ACTIONS, R: true })
    })
  })

  it('the modules the backend names are shown with what is in force, default and explicit alike', async () => {
    const page = await opened([
      { module: 'API', actions: ['R', 'X'], customized: true },
      { module: 'NODE', actions: [], customized: true },
      { module: 'FIREWALL', actions: ['R'], customized: false }
    ])

    expect(rowOf(page, 'API')).toEqual({ module: 'API', customized: true, actions: { ...NO_ACTIONS, R: true, X: true } })
    // an explicit row with nothing in it: the module is taken away entirely, read included
    expect(rowOf(page, 'NODE')).toEqual({ module: 'NODE', customized: true, actions: { ...NO_ACTIONS } })
    expect(rowOf(page, 'FIREWALL')).toEqual({ module: 'FIREWALL', customized: false, actions: { ...NO_ACTIONS, R: true } })
  })

  it('a module the answer did not name is still listed, as its default', async () => {
    const page = await opened([{ module: 'API', actions: ['R'], customized: false }])

    expect(rowOf(page, 'VERSION')).toEqual({ module: 'VERSION', customized: false, actions: { ...NO_ACTIONS, R: true } })
  })
})

describe('user permissions: what is saved', () => {
  // Regression: a module with nothing checked was simply left out of the request, which put it
  // back on the default — read-only — so a module could never be taken away entirely
  it('sends the 自定义 rows only, as they stand: an empty one included', async () => {
    const page = await opened([
      { module: 'API', actions: ['R', 'X'], customized: true },
      { module: 'NODE', actions: [], customized: true },
      { module: 'FIREWALL', actions: ['R'], customized: false }
    ])

    expect(savedItems(page)).toEqual([
      { module: 'API', actions: ['R', 'X'] },
      { module: 'NODE', actions: [] }
    ])
  })

  it('a fresh USER left as they are saves an empty set: every module stays on its default', async () => {
    const page = await opened([])

    expect(savedItems(page)).toEqual([])
  })

  it('switching a module to 自定义 starts from what was in force, so read can be taken away too', async () => {
    const page = await opened([])
    const row = rowOf(page, 'API')
    row.customized = true
    methods.handleCustomizedChange.call(page, row)
    expect(row.actions).toEqual({ ...NO_ACTIONS, R: true })

    row.actions.R = false
    expect(savedItems(page)).toEqual([{ module: 'API', actions: [] }])
  })

  it('switching back to 默认 shows the default again, and the module is no longer sent', async () => {
    const page = await opened([{ module: 'API', actions: [], customized: true }])
    const row = rowOf(page, 'API')
    row.customized = false
    methods.handleCustomizedChange.call(page, row)

    expect(row.actions).toEqual({ ...NO_ACTIONS, R: true })
    expect(savedItems(page)).toEqual([])
  })
})

describe('user permissions: an ADMIN target', () => {
  it('passes everything: every action is shown ticked, and the box offers no way to edit', async () => {
    const page = await opened([], 'ADMIN')

    page.permissionRows.forEach(row => {
      expect(row.actions).toEqual({ R: true, C: true, U: true, D: true, X: true })
    })
    expect(source).toMatch(/<el-button v-if="permissionTargetRole !== 'ADMIN'"\s+type="primary"\s+@click="handleSavePermissions">/)
    expect(source).toMatch(/<el-switch v-model="scope\.row\.customized"[\s\S]*?:disabled="permissionTargetRole === 'ADMIN'"/)
  })

  it('is still offered the box, saying that the matrix does not apply to it', () => {
    expect(source).toMatch(/v-if="permissionTargetRole === 'ADMIN'"\s+style="margin-bottom:10px;">\s+<el-alert :title="\$t\('userManage\.adminBypassNote'\)"/)
  })
})

describe('user permissions: the wording of the box', () => {
  it('names the two modes and spells out what an empty 自定义 row means, in both languages', () => {
    expect(zh.userManage.customized).toBe('自定义')
    expect(en.userManage.customized).toBe('Custom')
    expect(zh.userManage.defaultMode).toBe('默认')
    expect(en.userManage.defaultMode).toBe('Default')
    expect(zh.userManage.permissionMode).toBe('模式')
    expect(en.userManage.permissionMode).toBe('Mode')

    expect(zh.userManage.defaultNote).toContain('「默认」')
    expect(zh.userManage.defaultNote).toContain('「自定义」')
    expect(zh.userManage.defaultNote).toContain('连查看也没有')
    expect(en.userManage.defaultNote).toContain('"Default"')
    expect(en.userManage.defaultNote).toContain('"Custom"')
    expect(en.userManage.defaultNote).toContain('no permission at all')
    // the template reads all three through $t(), so the language switch reaches them
    expect(source).toContain("$t('userManage.customized')")
    expect(source).toContain("$t('userManage.defaultMode')")
    expect(source).toContain("$t('userManage.permissionMode')")
  })
})
