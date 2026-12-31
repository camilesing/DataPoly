// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import * as pagedFetch from '../src/utils/pagedFetch.js'
import { loadViewOptions } from './helpers/sfcScript'

const readSource = file => readFileSync(new NodeURL(file, import.meta.url), 'utf8')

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

// Every list page with a delete and a pager, with the name of its current-page field. The
// interface list and the module list were fixed before; the others were left behind.
const PAGES = [
  ['the datasource list', loadViewOptions('../../src/views/datasource/list.vue'), 'currentPage'],
  ['the auth group list', loadViewOptions('../../src/views/setting/group.vue'), 'currentPageNum'],
  ['the app client list', loadViewOptions('../../src/views/setting/client.vue'), 'currentPage'],
  ['the MCP token list', loadViewOptions('../../src/views/mcp/client.vue'), 'currentPageNum'],
  ['the MCP tool list', loadViewOptions('../../src/views/mcp/tool.vue', { '@/utils/pagedFetch': pagedFetch }), 'currentPage']
]

// A list page standing on page `current` with the given rows; its load is recorded instead of sent
function pageOf (view, pageField, current, rows, deleteAnswer) {
  const page = view.data.call({ $t: key => key })
  page[pageField] = current
  page.tableData = rows
  page.loadData = vi.fn()
  page.$t = key => key
  page.$confirm = vi.fn(() => Promise.resolve())
  page.$http = { delete: vi.fn(() => Promise.resolve(deleteAnswer || { data: { code: 0 } })) }
  return page
}

describe.each(PAGES)('%s: the page it was on must still exist after a delete', (name, view, pageField) => {
  // Regression: deleting the last row of the last page reloaded that page, which no longer
  // existed — an empty table, with the pager pointing past the end
  it('steps back one page when it was the only row left on a page beyond the first', async () => {
    const page = pageOf(view, pageField, 3, [{ id: 9 }])
    view.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page[pageField]).toBe(2)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('stays where it is while other rows remain on the page', async () => {
    const page = pageOf(view, pageField, 3, [{ id: 9 }, { id: 8 }])
    view.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page[pageField]).toBe(3)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('stays on the first page when its last row goes', async () => {
    const page = pageOf(view, pageField, 1, [{ id: 9 }])
    view.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page[pageField]).toBe(1)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('a delete the backend refuses moves nowhere and reloads nothing', async () => {
    const page = pageOf(view, pageField, 3, [{ id: 9 }], { data: { code: 500, message: 'in use' } })
    view.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page[pageField]).toBe(3)
    expect(page.loadData).not.toHaveBeenCalled()
  })
})

// user/manage has no delete at all, and service/search (the online interfaces) neither: there is
// nothing to step back from on those two
describe('the pages without a delete are not touched', () => {
  it.each([
    ['the admin user list', '../src/views/user/manage.vue'],
    ['the online interface list', '../src/views/service/search.vue']
  ])('%s has no delete handler', (_, file) => {
    const source = readSource(file)
    expect(source).not.toMatch(/handleDelete\s*(\(|:\s*function)/)
  })
})

describe('the deprecated online-interface page: a new result set starts on page 1', () => {
  // It has no delete either; its empty-page defect is the pager's: another module, or another
  // page size, was read on the page the user happened to stand on
  const view = loadViewOptions('../../src/views/service/interface.vue', { '@/utils/pagedFetch': pagedFetch })

  function pageOf () {
    const page = Object.assign(view.data.call({ $t: key => key }), view.methods, {
      currentModuleId: 0,
      currentPageNum: 4,
      currentPageSize: 10,
      currentAccessPageNum: 3,
      currentAccessPageSize: 10,
      $http: { get: vi.fn(() => Promise.resolve({ data: { code: 0 } })) },
      $route: { path: '/service/interface', query: {} },
      $router: { replace: vi.fn(() => Promise.resolve()) }
    })
    page.reloadInterfaceList = vi.fn()
    page.reloadAccessLogList = vi.fn()
    return page
  }

  it('choosing another module reads it from its first page', () => {
    const page = pageOf()
    view.methods.handleTreeNodeClick.call(page, { parent: 0, value: 7 })
    expect(page.currentPageNum).toBe(1)
    expect(page.reloadInterfaceList).toHaveBeenCalledTimes(1)
  })

  it('another page size starts again from page 1', () => {
    const page = pageOf()
    view.methods.handleSizeChange.call(page, 40)
    expect(page.currentPageNum).toBe(1)
    expect(page.currentPageSize).toBe(40)
    expect(page.reloadInterfaceList).toHaveBeenCalledTimes(1)
  })

  it('and so does another page size of the access log', () => {
    const page = pageOf()
    view.methods.handleAccessSizeChange.call(page, 40)
    expect(page.currentAccessPageNum).toBe(1)
    expect(page.reloadAccessLogList).toHaveBeenCalledTimes(1)
  })
})
