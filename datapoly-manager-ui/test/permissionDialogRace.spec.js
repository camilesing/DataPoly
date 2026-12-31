// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/user/manage.vue')
const methods = view.methods

const EFFECTIVE = '/datapoly/manager/api/v1/user/permission/effective'

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// jsdom leaves window.alert unimplemented; the failure branch calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

function deferred () {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

/** The admin user page with nobody's permission box open; `$http.get` is the spy. */
function pageOf () {
  return Object.assign(view.data(), methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: httpOf(vi.fn())
  })
}

// What /user/permission/effective answers: an explicit row...
const granted = (module, actions) => ({ module, actions, customized: true })
// ...and a module without one, which is read-only for a USER
const byDefault = module => ({ module, actions: ['R'], customized: false })
const NO_ACTIONS = { R: false, C: false, U: false, D: false, X: false }
const actionsOf = (page, module) => page.permissionRows.find(row => row.module === module).actions
const customizedOf = (page, module) => page.permissionRows.find(row => row.module === module).customized

// Click alice's row, then bob's, and keep both answers in hand
function clickTwo (page) {
  const alice = deferred()
  const bob = deferred()
  page.$http.get.mockReturnValueOnce(alice.promise).mockReturnValueOnce(bob.promise)
  methods.handlePermissions.call(page, { username: 'alice', role: 'USER' })
  methods.handlePermissions.call(page, { username: 'bob', role: 'USER' })
  return { alice, bob }
}

describe('user permissions: two users clicked in a row', () => {
  // Regression: every answer was put on screen as it came. Click alice, then bob, and let
  // alice's answer arrive last: her rows were shown under bob's name, and saving wrote them to bob
  it("the answer to the earlier click is dropped, and the save stays bob's", async () => {
    const page = pageOf()
    const { alice, bob } = clickTwo(page)

    bob.resolve({ data: { code: 0, data: [granted('API', ['R', 'X']), byDefault('FIREWALL')] } })
    await flush()
    expect(page.permissionVisible).toBe(true)
    expect(page.permissionTarget).toBe('bob')
    expect(actionsOf(page, 'API')).toEqual({ ...NO_ACTIONS, R: true, X: true })
    // a module without a configured row is read-only, not empty
    expect(actionsOf(page, 'FIREWALL')).toEqual({ ...NO_ACTIONS, R: true })
    expect(customizedOf(page, 'FIREWALL')).toBe(false)

    alice.resolve({ data: { code: 0, data: [granted('FIREWALL', ['R', 'C', 'U', 'D', 'X'])] } })
    await flush()
    // still bob's matrix on screen
    expect(actionsOf(page, 'API')).toEqual({ ...NO_ACTIONS, R: true, X: true })
    expect(actionsOf(page, 'FIREWALL')).toEqual({ ...NO_ACTIONS, R: true })

    page.$http.mockReturnValueOnce(Promise.resolve({ data: { code: 0 } }))
    methods.handleSavePermissions.call(page)
    const save = page.$http.mock.calls[page.$http.mock.calls.length - 1][0]
    expect(save.url).toBe('/datapoly/manager/api/v1/user/permission/update')
    expect(JSON.parse(save.data)).toEqual({ username: 'bob', items: [{ module: 'API', actions: ['R', 'X'] }] })
  })

  it('the rows come from the effective matrix, asked for by username', async () => {
    const page = pageOf()
    page.$http.get.mockReturnValueOnce(Promise.resolve({ data: { code: 0, data: [] } }))
    methods.handlePermissions.call(page, { username: 'bob', role: 'USER' })
    await flush()
    const [url, config] = page.$http.get.mock.calls[0]
    expect(url).toBe(EFFECTIVE)
    expect(config).toEqual({ params: { username: 'bob' } })
  })

  it('a failure of the earlier click is not reported', async () => {
    const page = pageOf()
    const { alice, bob } = clickTwo(page)

    alice.resolve({ data: { code: 500, message: 'boom' } })
    await flush()
    expect(window.alert).not.toHaveBeenCalled()
    expect(page.permissionVisible).toBe(false)

    bob.resolve({ data: { code: 0, data: [] } })
    await flush()
    expect(page.permissionVisible).toBe(true)
  })

  it('the failure of the latest click is reported and opens nothing', async () => {
    const page = pageOf()
    const { alice, bob } = clickTwo(page)

    bob.resolve({ data: { code: 500, message: 'boom' } })
    await flush()
    expect(window.alert).toHaveBeenLastCalledWith('boom')
    expect(page.permissionVisible).toBe(false)

    alice.resolve({ data: { code: 0, data: [granted('FIREWALL', ['R', 'C', 'U', 'D', 'X'])] } })
    await flush()
    expect(page.permissionVisible).toBe(false)
    expect(page.permissionRows).toEqual([])
  })
})
