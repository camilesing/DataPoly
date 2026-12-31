// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import * as pagedFetch from '../src/utils/pagedFetch.js'

const view = loadViewOptions('../../src/views/mcp/tool.vue', { '@/utils/pagedFetch': pagedFetch })
const methods = view.methods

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

// an answer the test keeps in hand until it lets it arrive
function deferred () {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

const apisOf = module => ({ data: { code: 0, data: [{ id: 10 + module, name: 'api of module ' + module }] } })

/** The page around one state of its two dialogs; `answer` is what every request returns. */
function pageOf (answer) {
  return Object.assign(view.data.call({ $t: key => key }), methods, {
    $http: httpOf(vi.fn(() => (answer ? Promise.resolve(answer) : new Promise(() => {})))),
    loadModules: vi.fn(),
    $t: key => key
  })
}

describe('MCP tools: the api of a tool follows the module chosen for it', () => {
  // Regression: choosing another module emptied the api list but kept the apiId of the module
  // before. The box showed a bare number; the backend only checks that the api exists and is
  // online, so the tool went to an interface of another module without a word
  it('choosing another module drops the apiId chosen before', () => {
    const page = pageOf()
    Object.assign(page, {
      createform: { moduleId: 1, apiId: 11 },
      updateform: { id: 5, moduleId: 1, apiId: 12 },
      apiList: [{ id: 11 }, { id: 12 }]
    })

    methods.selectChangedModule.call(page, 2)

    expect(page.createform.apiId).toBeNull()
    expect(page.updateform.apiId).toBeNull()
    expect(page.apiList).toEqual([])
    // and the list of the module chosen now is what gets loaded
    const request = page.$http.mock.calls[0][0]
    expect(request.url).toBe('/datapoly/manager/api/v1/assignment/list')
    expect(JSON.parse(request.data).moduleId).toBe(2)
  })

  it('opening a tool for edit still shows the api it is linked to', async () => {
    const page = pageOf({ data: { code: 0, data: [{ id: 31, name: 'orders' }] } })

    methods.handleUpdate.call(page, 0, { id: 5, name: 'tool', description: 'd', moduleId: 3, apiId: 31 })
    await flush()

    expect(page.updateFormVisible).toBe(true)
    expect(page.updateform.moduleId).toBe(3)
    expect(page.updateform.apiId).toBe(31)
    expect(page.apiList).toEqual([{ id: 31, name: 'orders' }])
  })

  // Regression: two modules clicked before either answer arrived, and the answer of the first one
  // arrived last: it overwrote the list of the module on screen, and the api chosen from it went
  // under the wrong module
  it('the answer of the module chosen first arrives last: it is dropped', async () => {
    const page = pageOf()
    const of1 = deferred()
    const of2 = deferred()
    page.$http.mockReturnValueOnce(of1.promise).mockReturnValueOnce(of2.promise)

    methods.selectChangedModule.call(page, 1)
    methods.selectChangedModule.call(page, 2)
    of2.resolve(apisOf(2))
    await flush()
    expect(page.apiList).toEqual([{ id: 12, name: 'api of module 2' }])

    of1.resolve(apisOf(1))
    await flush()
    expect(page.apiList).toEqual([{ id: 12, name: 'api of module 2' }])
  })

  it('a failure of the module chosen first is not reported', async () => {
    const page = pageOf()
    const of1 = deferred()
    const of2 = deferred()
    page.$http.mockReturnValueOnce(of1.promise).mockReturnValueOnce(of2.promise)

    methods.selectChangedModule.call(page, 1)
    methods.selectChangedModule.call(page, 2)
    of1.resolve({ data: { code: 500, message: 'boom' } })
    await flush()
    expect(window.alert).not.toHaveBeenCalled()

    of2.resolve(apisOf(2))
    await flush()
    expect(page.apiList).toEqual([{ id: 12, name: 'api of module 2' }])
  })
})
