// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import * as chartTheme from '../src/assets/chart-theme.js'
import { loadViewOptions } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/service/detail.vue', { '@/assets/chart-theme': chartTheme })
const source = readFileSync(new NodeURL('../src/views/service/detail.vue', import.meta.url), 'utf8')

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

/** The detail page of interface 42, online as commit 7, with commit 9 picked in the switch box. */
function detailPage (answer) {
  return Object.assign(view.data.call({ $t: key => key }), view.methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: vi.fn(() => Promise.resolve(answer)),
    interfaceDetail: { id: 42 },
    currentCommitId: 7,
    selectCommitId: 9,
    versionDialogVisible: true,
    $route: { path: '/service/detail', query: { id: '42', commitId: '7' } },
    $router: { replace: vi.fn(() => Promise.resolve()) },
    reloadIntefaceDetail: vi.fn()
  })
}

describe('online interface detail: switching the live version', () => {
  // Regression: the switch changed the version that is online, but ?commitId= — the one judge of
  // the version on screen — kept naming the version from before: a refresh showed that one again
  it('a successful switch puts the version that went online on the route, keeping the interface', async () => {
    const page = detailPage({ data: { code: 0 } })

    view.methods.handleDeployVersion.call(page)
    await flush()

    expect(page.$http.mock.calls[0][0].url).toBe('/datapoly/manager/api/v1/assignment/deploy/42?commitId=9')
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/service/detail', query: { id: '42', commitId: 9 } })
    expect(page.currentCommitId).toBe(9)
    expect(page.reloadIntefaceDetail).toHaveBeenCalledTimes(1)
  })

  it('a switch the backend refuses leaves the route on the version that is still online', async () => {
    const page = detailPage({ data: { code: 500, message: 'nope' } })

    view.methods.handleDeployVersion.call(page)
    await flush()

    expect(page.$router.replace).not.toHaveBeenCalled()
    expect(page.currentCommitId).toBe(7)
    expect(window.alert).toHaveBeenLastCalledWith('service.onlineFailed' + 'nope')
  })

  // Regression: the button read like "switch the version being viewed"; it deploys, i.e. it changes
  // the LIVE version
  it('the button says what it does, in both languages', () => {
    expect(zh.service.switchVersion).toBe('切换线上版本')
    expect(en.service.switchVersion).toBe('Switch live version')
    const at = source.indexOf('@click="handleSwitchVersion(interfaceDetail)"')
    const button = source.slice(source.lastIndexOf('<el-button', at), source.indexOf('</el-button>', at))
    expect(button).toContain("{{ $t('service.switchVersion') }}")
  })
})
