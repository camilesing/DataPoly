// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/interface/common.vue')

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

/** The detail page of interface 42 standing on the route described by `query`. */
function pageOf (query, request) {
  return Object.assign({}, view.methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: vi.fn(() => request),
    showVersionDrawer: true,
    showVersionDetail: false,
    viewedVersion: null,
    $route: { path: '/interface/detail', query: query },
    $router: { replace: vi.fn(() => Promise.resolve()) },
    applyAssignmentDetail: vi.fn(),
    loadAssignmentDetail: vi.fn(),
    loadVersionSnapshot: vi.fn()
  })
}

const snapshot = version => ({ data: { code: 0, data: { version: version, detail: { id: 42, name: 'orders' } } } })

describe('interface detail: a version viewed from the drawer', () => {
  // Regression: ?commitId= is the one judge of "a version is being viewed", but the drawer only put
  // the snapshot on screen — the route kept naming the draft, and a refresh fell back to it
  it('puts the commit of the chosen version on the route, keeping the interface', () => {
    const page = pageOf({ id: '42' }, Promise.resolve())

    view.methods.handleShowVersionDetail.call(page, 0, { commitId: 99 })

    expect(page.showVersionDrawer).toBe(false)
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: '42', commitId: 99 } })
    expect(page.loadVersionSnapshot).toHaveBeenCalledWith(99, true)
  })

  it('another version chosen from inside a snapshot replaces the commit on the route', () => {
    const page = pageOf({ id: '42', commitId: '98' }, Promise.resolve())

    view.methods.handleShowVersionDetail.call(page, 0, { commitId: 99 })

    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: '42', commitId: 99 } })
  })

  it('a snapshot that arrives goes on screen as the viewed version, and the route is left alone', async () => {
    const page = pageOf({ id: '42', commitId: '99' }, Promise.resolve(snapshot(3)))

    view.methods.loadVersionSnapshot.call(page, 99, true)
    await flush()

    expect(page.applyAssignmentDetail).toHaveBeenCalledWith({ id: 42, name: 'orders' })
    expect(page.viewedVersion).toBe(3)
    expect(page.showVersionDetail).toBe(true)
    expect(page.$message).toHaveBeenCalledWith('common2.switchVersionSuccess' + 3 + 'common2.switchVersionEnd')
    expect(page.$router.replace).not.toHaveBeenCalled()
    expect(page.loadAssignmentDetail).not.toHaveBeenCalled()
  })

  // A refresh on a route that names a version nobody can show must not land on a blank read-only
  // page: the commitId goes off the route and the draft is loaded instead
  it('a snapshot that is refused takes the commit off the route and falls back to the draft', async () => {
    const page = pageOf({ id: '42', commitId: '99' }, Promise.resolve({ data: { code: 500, message: 'gone' } }))

    view.methods.loadVersionSnapshot.call(page, 99, true)
    await flush()

    expect(window.alert).toHaveBeenLastCalledWith('common2.queryFailed' + 'gone')
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: '42' } })
    expect(page.showVersionDetail).toBe(false)
    expect(page.viewedVersion).toBeNull()
    expect(page.loadAssignmentDetail).toHaveBeenCalledTimes(1)
  })

  it('the same when the request dies on the wire', async () => {
    const page = pageOf({ id: '42', commitId: '99' }, Promise.reject(new Error('down')))

    view.methods.loadVersionSnapshot.call(page, 99, true)
    await flush()

    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: '42' } })
    expect(page.showVersionDetail).toBe(false)
    expect(page.loadAssignmentDetail).toHaveBeenCalledTimes(1)
  })

  it('leaving the version view on purpose takes the commit off the route the same way', () => {
    const page = pageOf({ id: '42', commitId: '99' }, Promise.resolve())
    page.showVersionDetail = true
    page.viewedVersion = 3

    view.methods.handleExitShowVersionDetail.call(page)

    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: '42' } })
    expect(page.showVersionDetail).toBe(false)
    expect(page.loadAssignmentDetail).toHaveBeenCalledTimes(1)
  })

  it('a route that names no version is not rewritten when the draft is what is shown', () => {
    const page = pageOf({ id: '42' }, Promise.resolve())
    page.showVersionDetail = true

    view.methods.leaveVersionView.call(page)

    expect(page.$router.replace).not.toHaveBeenCalled()
  })
})
