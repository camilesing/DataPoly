// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const methods = loadViewOptions('../../src/views/setting/group.vue').methods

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

// What the tree of `group` looks like: one module with one checked api
const treeOf = group => ({
  data: { code: 0, data: [{ name: 'module of ' + group, children: [{ id: 'api-' + group, selected: true }] }] }
})

/** The group page with the modify-relation dialog of nobody open; `$http.get` is the spy. */
function pageOf () {
  return {
    moduleAssignments: [],
    initCheckedKeys: [],
    currentGroupId: 0,
    relationReady: false,
    relationRequestId: 0,
    relationFormVisible: false,
    uuid: methods.uuid,
    $t: key => key,
    $message: () => {},
    $http: httpOf(vi.fn()),
    $refs: { relationTree: { getCheckedKeys: () => [] } }
  }
}

// Click group 5's row, then group 6's, and keep both answers in hand
function clickTwo (page) {
  const first = deferred()
  const second = deferred()
  page.$http.get.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
  methods.handleRelation.call(page, 0, { id: 5 })
  methods.handleRelation.call(page, 0, { id: 6 })
  return { first, second }
}

const modulesOf = page => page.moduleAssignments.map(item => item.name)

describe('setting group: the modify-relation dialog of two groups clicked in a row', () => {
  // Regression: relationReady told that a tree had arrived, not that it was the tree of the
  // group on screen. Click 5, then 6, and let the tree of 5 arrive last: it was shown while
  // the save still went to 6
  it('the tree of the earlier click is dropped, and the save keeps the group it was opened for', async () => {
    const page = pageOf()
    const { first, second } = clickTwo(page)

    second.resolve(treeOf(6))
    await flush()
    expect(page.currentGroupId).toBe(6)
    expect(modulesOf(page)).toEqual(['module of 6'])
    expect(page.relationReady).toBe(true)
    const keysOf6 = page.initCheckedKeys.slice()
    expect(keysOf6).toEqual(['api-6'])

    first.resolve(treeOf(5))
    await flush()
    expect(modulesOf(page)).toEqual(['module of 6'])
    expect(page.initCheckedKeys).toEqual(keysOf6)

    page.$refs.relationTree.getCheckedKeys = () => keysOf6
    page.$http.mockReturnValueOnce(Promise.resolve({ data: { code: 0 } }))
    methods.handleRelationSave.call(page)
    const save = page.$http.mock.calls[page.$http.mock.calls.length - 1][0]
    expect(save.url).toBe('/datapoly/manager/api/v1/assignment/group/6')
    expect(save.data).toEqual(keysOf6)
  })

  it('a failure of the earlier click is not reported', async () => {
    const page = pageOf()
    const { first, second } = clickTwo(page)

    first.resolve({ data: { code: 500, message: 'boom' } })
    await flush()
    expect(window.alert).not.toHaveBeenCalled()

    second.resolve(treeOf(6))
    await flush()
    expect(page.relationReady).toBe(true)
    expect(modulesOf(page)).toEqual(['module of 6'])
  })

  it('the failure of the latest click is reported, and no earlier tree stands in for it', async () => {
    const page = pageOf()
    const { first, second } = clickTwo(page)

    second.resolve({ data: { code: 500, message: 'boom' } })
    await flush()
    expect(window.alert).toHaveBeenLastCalledWith('setting.loadFailed' + 'boom')

    first.resolve(treeOf(5))
    await flush()
    expect(page.relationReady).toBe(false)
    expect(modulesOf(page)).toEqual([])

    methods.handleRelationSave.call(page)
    expect(page.$http.mock.calls).toHaveLength(2)
  })
})
