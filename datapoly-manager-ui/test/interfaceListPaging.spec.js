// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

const list = loadViewOptions('../../src/views/interface/list.vue')
const modules = loadViewOptions('../../src/views/interface/module.vue')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// A list page standing on page `current` with the given rows; its load is recorded instead of sent
function pageOf (view, current, rows, deleteAnswer) {
  const page = view.data.call({ $t: key => key })
  page[page.currentPageNum === undefined ? 'currentPage' : 'currentPageNum'] = current
  page.tableData = rows
  page.loadData = vi.fn()
  page.$t = key => key
  page.$confirm = vi.fn(() => Promise.resolve())
  page.$http = { delete: vi.fn(() => Promise.resolve(deleteAnswer || { data: { code: 0 } })) }
  return page
}

// jsdom leaves window.alert unimplemented; the failure branch calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

describe('interface list: a new query starts from page 1', () => {
  // Regression: both handlers reloaded the page the user happened to stand on, so a filter that
  // left fewer pages (or a bigger page size) asked for a page the answer no longer had — an
  // empty table
  it('handleSearch goes back to page 1', () => {
    const page = pageOf(list, 7, [])
    list.methods.handleSearch.call(page)
    expect(page.currentPage).toBe(1)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('handleSizeChange goes back to page 1 as well', () => {
    const page = pageOf(list, 7, [])
    list.methods.handleSizeChange.call(page, 40)
    expect(page.currentPage).toBe(1)
    expect(page.pageSize).toBe(40)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })
})

describe('deleting a row: the page it was on must still exist afterwards', () => {
  it('steps back one page when it was the only row left on a page beyond the first', async () => {
    const page = pageOf(list, 3, [{ id: 9 }])
    list.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page.currentPage).toBe(2)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('stays where it is while other rows remain on the page', async () => {
    const page = pageOf(list, 3, [{ id: 9 }, { id: 8 }])
    list.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page.currentPage).toBe(3)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('stays on the first page when its last row goes', async () => {
    const page = pageOf(list, 1, [{ id: 9 }])
    list.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page.currentPage).toBe(1)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('a delete the backend refuses moves nowhere and reloads nothing', async () => {
    const page = pageOf(list, 3, [{ id: 9 }], { data: { code: 500, message: 'in use' } })
    list.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page.currentPage).toBe(3)
    expect(page.loadData).not.toHaveBeenCalled()
    expect(window.alert).toHaveBeenLastCalledWith('interface.deleteFailed' + 'in use')
  })

  it('the module list steps back the same way', async () => {
    const page = pageOf(modules, 3, [{ id: 9 }])
    modules.methods.handleDelete.call(page, 0, { id: 9 })
    await flush()
    expect(page.currentPageNum).toBe(2)
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })
})
