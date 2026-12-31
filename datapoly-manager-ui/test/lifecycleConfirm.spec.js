// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import * as pagedFetch from '../src/utils/pagedFetch.js'
import { loadViewOptions } from './helpers/sfcScript'

const list = loadViewOptions('../../src/views/interface/list.vue', { '@/utils/pagedFetch': pagedFetch })
const common = loadViewOptions('../../src/views/interface/common.vue')
const listSource = readFileSync(new NodeURL('../src/views/interface/list.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))
// A question the user closed without answering: it never settles
const dismissed = () => new Promise(() => {})
const WARNING_BOX = {
  confirmButtonText: 'common.confirm',
  cancelButtonText: 'common.cancel',
  type: 'warning'
}

describe('interface list: going offline', () => {
  // Regression: the click retired the interface at once, while publish, quick online and delete
  // all ask first — and an offline interface cuts its callers off the moment it is retired
  function pageOf (confirm) {
    return {
      $t: key => key,
      $confirm: vi.fn(confirm),
      $message: vi.fn(),
      $http: vi.fn(() => Promise.resolve({ data: { code: 0 } })),
      loadData: vi.fn()
    }
  }

  it('asks first, and nothing is sent before the answer', async () => {
    const page = pageOf(() => Promise.resolve())

    list.methods.handleOffline.call(page, 0, { id: 9 })

    expect(page.$confirm).toHaveBeenCalledWith('interface.offlineConfirm' + 9 + '?', 'common.warning', WARNING_BOX)
    expect(page.$http).not.toHaveBeenCalled()
    await flush()
    expect(page.$http).toHaveBeenCalledTimes(1)
    expect(page.$http.mock.calls[0][0].method).toBe('PUT')
    expect(page.$http.mock.calls[0][0].url).toBe('/datapoly/manager/api/v1/assignment/retire/9')
    expect(page.$message).toHaveBeenCalledWith('interface.offlineSuccess')
    expect(page.loadData).toHaveBeenCalledTimes(1)
  })

  it('a question closed without an answer leaves the interface online', async () => {
    const page = pageOf(dismissed)

    list.methods.handleOffline.call(page, 0, { id: 9 })
    await flush()

    expect(page.$http).not.toHaveBeenCalled()
    expect(page.loadData).not.toHaveBeenCalled()
  })

  it('the button keeps its gate: API U, on a row that is online', () => {
    const at = listSource.indexOf('@click="handleOffline(scope.$index, scope.row)"')
    const tag = listSource.slice(listSource.lastIndexOf('<el-button', at), listSource.indexOf('>', at) + 1)
    expect(tag).toMatch(/v-if="\$can\('API','U'\) && scope\.row\.status===true"/)
  })
})

describe('interface edit page: quick online', () => {
  // Regression: one click saved the draft, published a version and put it online, with no question —
  // while the list page's quick online asks
  function pageOf (confirm) {
    return {
      submitting: false,
      $t: key => key,
      $confirm: vi.fn(confirm),
      validateAndSubmit: vi.fn()
    }
  }

  it('asks first, and only a confirmed answer saves, publishes and deploys', async () => {
    const page = pageOf(() => Promise.resolve())

    common.methods.handleQuickOnline.call(page)

    expect(page.$confirm).toHaveBeenCalledWith('common2.quickOnlineConfirm', 'common.warning', WARNING_BOX)
    expect(page.validateAndSubmit).not.toHaveBeenCalled()
    await flush()
    expect(page.validateAndSubmit).toHaveBeenCalledTimes(1)
    expect(page.validateAndSubmit).toHaveBeenCalledWith(true)
  })

  it('a question closed without an answer submits nothing', async () => {
    const page = pageOf(dismissed)

    common.methods.handleQuickOnline.call(page)
    await flush()

    expect(page.validateAndSubmit).not.toHaveBeenCalled()
  })

  it('a quick online that is already running is neither asked for nor started twice', () => {
    const page = pageOf(() => Promise.resolve())
    page.submitting = true

    common.methods.handleQuickOnline.call(page)

    expect(page.$confirm).not.toHaveBeenCalled()
    expect(page.validateAndSubmit).not.toHaveBeenCalled()
  })

  it('the question names what is about to happen, in both languages', async () => {
    const zh = (await import('../src/lang/zh-CN.js')).default
    const en = (await import('../src/lang/en-US.js')).default
    expect(zh.common2.quickOnlineConfirm).toContain('快速上线')
    expect(en.common2.quickOnlineConfirm).toContain('Quick online')
    expect(zh.interface.offlineConfirm).toContain('下线')
    expect(en.interface.offlineConfirm).toContain('offline')
  })
})
