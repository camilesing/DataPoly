// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import urlencode from 'urlencode'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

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

  // Regression: the hints outlived the tree that collected them. Choosing another data source (or
  // reopening the metadata view) rebuilt the tree, and expanding a schema of the same name appended
  // its tables to the names still held from before — the completion offered every one twice
  it('rebuilding the tree (another data source chosen) starts the hints over, in the editor too', async () => {
    const page = treePage()
    page.$http = httpOf(vi.fn(request => Promise.resolve(request.url.indexOf('/schemas/') !== -1
      ? { data: { code: 0, data: ['demo'] } }
      : { data: { code: 0, data: ['t_user'] } })))
    page.tableHints = { demo: ['t_user'] }
    page.treeData = [{ label: 'demo' }]
    page.showTree = true
    page.$refs = { sqlEditors: { setTableHints: vi.fn() } }

    vi.useFakeTimers()
    try {
      page.createParam.dataSourceId = 6
      view.methods.loadTreeData.call(page)
      // gone with the tree they belonged to, before the new one is even asked for
      expect(page.tableHints).toEqual({})
      expect(page.$refs.sqlEditors.setTableHints).toHaveBeenLastCalledWith({})
      vi.advanceTimersByTime(500)
    } finally {
      vi.useRealTimers()
    }
    await flush()
    expect(page.treeData.map(node => node.label)).toEqual(['demo'])

    view.methods.loadTablesList.call(page, vi.fn(), 6, 'demo', 'TABLE')
    await flush()
    expect(page.tableHints.demo).toEqual(['t_user'])
  })
})
