// Use of this source code is governed by a BSD license
import { describe, it, expect, vi } from 'vitest'
import urlencode from 'urlencode'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/interface/common.vue', { urlencode })

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// The interface page with its metadata tree open on datasource 5
function treePage (answer) {
  return {
    createParam: { dataSourceId: 5 },
    tableHints: {},
    $t: key => key,
    $alert: vi.fn(),
    $http: vi.fn(() => answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer))
  }
}

const refused = { data: { code: 500, message: 'boom' } }

describe('interface common: the metadata tree', () => {
  // Regression: a lazy node whose load failed was never resolved, so it kept spinning
  it('loadTablesList ends the node with an empty list when the tables are refused', async () => {
    const page = treePage(refused)
    const resolve = vi.fn()
    view.methods.loadTablesList.call(page, resolve, 5, 'demo', 'TABLE')
    await flush()
    expect(page.$alert).toHaveBeenCalledTimes(1)
    expect(resolve).toHaveBeenCalledWith([])
  })

  it('loadTablesList ends the node the same way when the request itself fails', async () => {
    const page = treePage(new Error('down'))
    const resolve = vi.fn()
    view.methods.loadTablesList.call(page, resolve, 5, 'demo', 'VIEW')
    await flush()
    expect(resolve).toHaveBeenCalledWith([])
    expect(page.$alert).not.toHaveBeenCalled()
  })

  it('loadColumnList ends the node with an empty list when the columns are refused', async () => {
    const page = treePage(refused)
    const resolve = vi.fn()
    view.methods.loadColumnList.call(page, resolve, 5, 'demo', 't_user')
    await flush()
    expect(page.$alert).toHaveBeenCalledTimes(1)
    expect(resolve).toHaveBeenCalledWith([])
  })

  it('loadColumnList ends the node when the request itself fails', async () => {
    const page = treePage(new Error('down'))
    const resolve = vi.fn()
    view.methods.loadColumnList.call(page, resolve, 5, 'demo', 't_user')
    await flush()
    expect(resolve).toHaveBeenCalledWith([])
  })

  it('a schema loaded a second time (its views after its tables) merges its names into one flat list', async () => {
    // Regression: the second load pushed the whole new array in as a single entry
    const page = treePage({ data: { code: 0, data: ['t_user'] } })
    page.tableHints = { demo: ['t_order', 't_order_item'] }
    page.$refs = { sqlEditors: { setTableHints: vi.fn() } }
    const resolve = vi.fn()

    view.methods.loadTablesList.call(page, resolve, 5, 'demo', 'TABLE')
    await flush()

    expect(page.tableHints.demo).toEqual(['t_order', 't_order_item', 't_user'])
    expect(page.$refs.sqlEditors.setTableHints).toHaveBeenCalledWith(page.tableHints)
    expect(resolve.mock.calls[0][0].map(node => node.label)).toEqual(['t_user'])
    expect(page.$alert).not.toHaveBeenCalled()
  })
})
