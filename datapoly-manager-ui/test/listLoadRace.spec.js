// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/interface/list.vue')
const methods = view.methods

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

function deferred () {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

/** The interface list page with `$http` as the spy. */
function pageOf () {
  return Object.assign(view.data(), methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: httpOf(vi.fn())
  })
}

const pageOfRows = (page, rows, total) => ({ data: { code: 0, data: rows, pagination: { page, size: 10, total } } })

describe('interface list: two page requests in a row', () => {
  // Regression: every answer was put on screen as it came. Ask for page 3, then page 1; page 3's answer
  // arriving last put its rows and its page number back, while the filter still showed the newer choice
  it('the answer to the earlier request is dropped', async () => {
    const page = pageOf()
    const slow = deferred()
    const fast = deferred()
    page.$http.mockReturnValueOnce(slow.promise).mockReturnValueOnce(fast.promise)

    page.currentPage = 3
    methods.loadData.call(page)
    page.currentPage = 1
    methods.loadData.call(page)

    fast.resolve(pageOfRows(1, [{ id: 2 }], 1))
    await flush()
    slow.resolve(pageOfRows(3, [{ id: 1 }, { id: 3 }], 30))
    await flush()

    expect(page.tableData).toEqual([{ id: 2 }])
    expect(page.currentPage).toBe(1)
    expect(page.totalCount).toBe(1)
  })

  it('an answer to the latest request is shown, as before', async () => {
    const page = pageOf()
    const only = deferred()
    page.$http.mockReturnValueOnce(only.promise)
    methods.loadData.call(page)
    only.resolve(pageOfRows(1, [{ id: 9 }], 9))
    await flush()
    expect(page.tableData).toEqual([{ id: 9 }])
    expect(page.totalCount).toBe(9)
  })
})
